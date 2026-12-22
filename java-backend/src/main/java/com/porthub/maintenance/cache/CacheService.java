package com.porthub.maintenance.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.porthub.maintenance.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Redis 会话记忆 + 工单草稿暂存；Redis 不可用时自动退化为进程内缓存。key 与 Python 版保持一致。 */
@Service
public class CacheService {
    private static final Logger log = LoggerFactory.getLogger(CacheService.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final AppProperties props;
    private final Map<String, MemEntry> memory = new ConcurrentHashMap<>();
    private volatile boolean redisAvailable;
    private volatile String backend;

    private record MemEntry(long expireAtMillis, String raw) {
    }

    public CacheService(ObjectProvider<StringRedisTemplate> provider, ObjectMapper mapper, AppProperties props) {
        this.redis = provider.getIfAvailable();
        this.mapper = mapper;
        this.props = props;
        this.redisAvailable = this.redis != null;
        this.backend = this.redis != null ? "redis" : "memory";
        if (this.redis != null) {
            try {
                String pong = this.redis.execute((RedisCallback<String>) c -> c.ping());
                if (!"PONG".equalsIgnoreCase(pong)) throw new IllegalStateException("unexpected ping reply: " + pong);
            } catch (Exception e) {
                log.warn("Redis 不可用，会话记忆使用进程内缓存：{}", e.getMessage());
                this.redisAvailable = false;
                this.backend = "memory";
            }
        }
    }

    public String backend() {
        return backend;
    }

    public boolean ping() {
        if (!redisAvailable || redis == null) return true;
        try {
            String pong = redis.execute((RedisCallback<String>) c -> c.ping());
            return "PONG".equalsIgnoreCase(pong);
        } catch (Exception e) {
            return false;
        }
    }

    private void degrade(Exception e) {
        log.warn("Redis 操作失败，降级为内存缓存：{}", e.getMessage());
        redisAvailable = false;
        backend = "memory";
    }

    // ------------------------------------------------------------ 基础读写
    private String getRaw(String key) {
        if (redisAvailable && redis != null) {
            try {
                return redis.opsForValue().get(key);
            } catch (Exception e) {
                degrade(e);
            }
        }
        MemEntry entry = memory.get(key);
        if (entry == null) return null;
        if (entry.expireAtMillis() < System.currentTimeMillis()) {
            memory.remove(key);
            return null;
        }
        return entry.raw();
    }

    private void setRaw(String key, String raw, long ttlSeconds) {
        if (redisAvailable && redis != null) {
            try {
                redis.opsForValue().set(key, raw, Duration.ofSeconds(ttlSeconds));
                return;
            } catch (Exception e) {
                degrade(e);
            }
        }
        memory.put(key, new MemEntry(System.currentTimeMillis() + ttlSeconds * 1000L, raw));
    }

    private void deleteKey(String key) {
        if (redisAvailable && redis != null) {
            try {
                redis.delete(key);
                return;
            } catch (Exception e) {
                degrade(e);
            }
        }
        memory.remove(key);
    }

    // ------------------------------------------------------------ 会话记忆
    public List<Map<String, String>> getHistory(String sessionId) {
        String raw = getRaw("pma:history:" + sessionId);
        if (raw == null || raw.isBlank()) return new ArrayList<>();
        try {
            List<Map<String, String>> list = mapper.readValue(raw, new TypeReference<List<Map<String, String>>>() {});
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public void appendHistory(String sessionId, String userMessage, String assistantMessage) {
        int maxMessages = props.getAgent().getHistoryTurns() * 2;
        List<Map<String, String>> history = getHistory(sessionId);
        history.add(turn("user", cut(userMessage, 2000)));
        history.add(turn("assistant", cut(assistantMessage, 4000)));
        if (history.size() > maxMessages) {
            history = new ArrayList<>(history.subList(history.size() - maxMessages, history.size()));
            if (!history.isEmpty() && "assistant".equals(history.get(0).get("role"))) {
                history.remove(0);
            }
        }
        try {
            setRaw("pma:history:" + sessionId, mapper.writeValueAsString(history), props.getRedis().getSessionTtlSeconds());
        } catch (Exception e) {
            log.warn("写入会话记忆失败：{}", e.getMessage());
        }
    }

    public void clearHistory(String sessionId) {
        deleteKey("pma:history:" + sessionId);
    }

    private static Map<String, String> turn(String role, String content) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private static String cut(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    // ------------------------------------------------------------ 工单草稿
    public void saveDraft(String draftId, Map<String, Object> draft) {
        saveDraft(draftId, draft, props.getRedis().getDraftTtlSeconds());
    }

    public void saveDraft(String draftId, Map<String, Object> draft, long ttlSeconds) {
        try {
            setRaw("pma:draft:" + draftId, mapper.writeValueAsString(draft), ttlSeconds);
        } catch (Exception e) {
            log.warn("保存草稿失败：{}", e.getMessage());
        }
    }

    public Map<String, Object> loadDraft(String draftId) {
        String raw = getRaw("pma:draft:" + draftId);
        if (raw == null || raw.isBlank()) return null;
        try {
            return mapper.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    public void deleteDraft(String draftId) {
        deleteKey("pma:draft:" + draftId);
    }
}