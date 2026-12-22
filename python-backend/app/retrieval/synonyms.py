"""检修领域同义词与关键词抽取。

现场口语（堵料、尾车、异响）和规程术语（保护开关、料位、回转）不是一套话，
检索前先做同义扩展，再做字符 n-gram 兜底切词。
"""
from __future__ import annotations

import re

# 同义/近义组：任一词命中，整组参与扩展
SYNONYM_GROUPS: list[tuple[str, ...]] = [
    ("堵料", "防堵", "料位", "料流", "堵塞", "堵煤", "积煤"),
    ("堵料开关", "料位开关", "堵料检测", "防堵开关"),
    ("开关", "保护开关", "限位开关", "急停开关", "拉绳开关", "跑偏开关"),
    ("润滑", "油脂", "润滑油", "油杯", "干油", "稀油"),
    ("漏油", "渗油", "油管", "液压站", "液压张紧", "油缸"),
    ("皮带", "输送带", "胶带", "橡皮胶带", "皮带机"),
    ("滚筒", "托辊", "改向滚筒", "传动滚筒"),
    ("跑偏", "蛇行", "偏移", "对中"),
    ("异响", "噪音", "振动", "抖动", "杂音"),
    ("过热", "温升", "温度高", "发热"),
    ("翻车机", "转子", "压车", "靠车", "定位车", "夹轮器"),
    ("装船机", "臂架", "伸缩", "回转", "俯仰", "溜筒", "尾车", "漏斗"),
    ("电气", "变频器", "变压器", "高压柜", "低压柜", "配电柜", "接线箱", "端子", "电缆"),
    ("除尘", "煤尘", "粉尘", "洒水", "喷雾", "积尘"),
    ("结构", "焊缝", "开裂", "螺栓", "锈蚀", "腐蚀", "轨道"),
    ("减速机", "联轴器", "制动器", "液力耦合器", "电动滚筒"),
]

# 口语词 → 规程用词（只参与向量/扩展召回，不算原始关键词直接命中）
RELATED_TERMS: dict[str, list[str]] = {
    "堵料": ["保护开关", "料位", "料流", "堵煤", "积煤"],
    "堵料开关": ["保护开关", "保护开关有效性检查", "开关线路"],
    "缺失": ["缺失", "损坏", "失效", "保护动作", "报警"],
    "异响": ["轴承", "润滑", "振动", "螺栓松动"],
    "漏油": ["液压", "油管", "油位", "渗漏"],
    "过热": ["温度", "散热", "风扇", "温升"],
    "跑偏": ["偏移", "滚筒", "托辊", "张紧", "调偏"],
    "不动作": ["动作可靠", "失灵", "卡阻"],
}

# 不参与检索的高频虚词/疑问词
STOPWORDS: set[str] = {
    "什么", "怎么", "如何", "是否", "可以", "需要", "现在", "只剩", "只有", "处理",
    "一下", "请问", "帮我", "看看", "查询", "查找", "知道", "告诉", "这个", "那个",
    "我们", "你们", "是不是", "有没有", "怎么办", "为什么", "哪里", "多少", "时间",
    "问题", "情况", "进行", "应该", "可能", "已经", "还是", "或者", "以及", "然后",
    "设备", "检查", "项目", "标准", "记录", "信息", "数据", "一下", "给我", "查一下",
    "要停机", "停机", "处理吗", "怎么处理", "的", "了", "吗", "呢", "啊", "和", "与",
}

_DEVICE_CODE_RE = re.compile(r"\b(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH)\d+(?:-\d+)?\b", re.IGNORECASE)
_CJK_RE = re.compile(r"[\u4e00-\u9fff]+")
_TOKEN_RE = re.compile(r"[A-Za-z]+\d+|\d+[A-Za-z]+|[A-Za-z]{2,}")


def extract_device_codes(text: str) -> list[str]:
    return [m.upper() for m in _DEVICE_CODE_RE.findall(text or "")]


def expand_related_terms(text: str) -> list[str]:
    expanded: list[str] = []
    for trigger, related in RELATED_TERMS.items():
        if trigger in (text or ""):
            expanded.extend(related)
    return list(dict.fromkeys(expanded))


def extract_terms(text: str, max_terms: int = 32) -> list[str]:
    """从自然语言中抽取用于关键词检索的候选词（同义组优先，n-gram 兜底）。"""
    raw = text or ""
    terms: list[str] = []

    def add(term: str) -> None:
        t = term.strip()
        if len(t) >= 2 and t not in STOPWORDS and t not in terms:
            terms.append(t)

    # 1) 同义组：只要组内任一词出现，整组加入
    for group in SYNONYM_GROUPS:
        if any(term in raw for term in group):
            for term in group:
                add(term)
    # 2) 相关术语扩展
    for term in expand_related_terms(raw):
        add(term)
    # 3) 字符 n-gram（2~4 字）兜底，过滤含虚词的组合
    for run in _CJK_RE.findall(raw):
        for n in (4, 3, 2):
            for i in range(max(0, len(run) - n + 1)):
                gram = run[i:i + n]
                if any(sw in gram for sw in ("的", "了", "吗", "呢", "啊", "现在", "处理", "需要", "是否", "怎么")):
                    continue
                add(gram)
    # 4) 英文/数字混合词
    for token in _TOKEN_RE.findall(raw):
        if not _DEVICE_CODE_RE.fullmatch(token):
            add(token.upper() if len(token) <= 4 else token)

    # 同义组/扩展词排在前面，n-gram 排后面，控制总数
    return terms[:max_terms]


def build_query_text(text: str) -> str:
    """向量检索用的查询文本：原问题 + 同义/相关扩展词。"""
    extra = [t for t in extract_terms(text) if t not in (text or "")]
    return " ".join([text or "", *extra]).strip()