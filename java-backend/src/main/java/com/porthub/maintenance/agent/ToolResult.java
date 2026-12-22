package com.porthub.maintenance.agent;

import java.util.LinkedHashMap;
import java.util.Map;

/** 工具统一返回结构：ok + 结构化数据 + 摘要 + 错误信息。 */
public record ToolResult(boolean ok, Map<String, Object> data, String summary, String error) {
    public static ToolResult ok(Map<String, Object> data, String summary) {
        return new ToolResult(true, data == null ? new LinkedHashMap<>() : data, summary, null);
    }

    public static ToolResult fail(String summary, String error) {
        return new ToolResult(false, new LinkedHashMap<>(), summary, error);
    }
}