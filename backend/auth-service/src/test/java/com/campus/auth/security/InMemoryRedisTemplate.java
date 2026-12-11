package com.campus.auth.security;

import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 内存版 StringRedisTemplate，供设备会话单测使用。
 *
 * <p>为什么用真实子类 + 动态代理，而不是 Mockito 桩：Redis 的操作接口大量使用可变参数
 * （{@code add(K, V...)}、{@code remove(K, Object...)}），Mockito 的参数匹配器在
 * "单值传参"与"数组传参"两种形态间容易失配，失配后返回 null，被业务侧的 Redis 降级
 * 兜底吞掉，测试只会看到"设备登记静默失败"，看不出是替身的问题。
 * 直接实现这几个方法，语义一目了然。
 *
 * <p>TTL 只记录不生效：设备相关用例不依赖过期，排除时间因素让断言更确定。
 */
public class InMemoryRedisTemplate extends StringRedisTemplate {

    private final Map<String, String> values = new HashMap<>();
    private final Map<String, Map<String, String>> hashes = new HashMap<>();
    private final Map<String, Set<String>> sets = new HashMap<>();
    private final Map<String, Long> ttlSeconds = new HashMap<>();

    private final ValueOperations<String, String> valueOps;
    private final HashOperations<String, String, String> hashOps;
    private final SetOperations<String, String> setOps;

    @SuppressWarnings("unchecked")
    public InMemoryRedisTemplate() {
        this.valueOps = (ValueOperations<String, String>) proxy(ValueOperations.class, this::handleValue);
        this.hashOps = (HashOperations<String, String, String>) proxy(HashOperations.class, this::handleHash);
        this.setOps = (SetOperations<String, String>) proxy(SetOperations.class, this::handleSet);
    }

    private interface Handler {
        Object invoke(String method, Object[] args);
    }

    private static Object proxy(Class<?> type, Handler handler) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    String name = method.getName();
                    switch (name) {
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "equals" -> {
                            return proxy == (args == null ? null : args[0]);
                        }
                        case "toString" -> {
                            return "InMemory" + type.getSimpleName();
                        }
                        default -> {
                            return handler.invoke(name, args == null ? new Object[0] : args);
                        }
                    }
                });
    }

    // ------------------------------------------------------------------ 操作实现

    private Object handleValue(String method, Object[] args) {
        switch (method) {
            case "set" -> {
                String key = (String) args[0];
                values.put(key, (String) args[1]);
                if (args.length == 3) {
                    Object ttl = args[2];
                    if (ttl instanceof Duration duration) {
                        ttlSeconds.put(key, duration.getSeconds());
                    } else if (ttl instanceof Long seconds) {
                        ttlSeconds.put(key, seconds);
                    }
                }
                return null;
            }
            case "get" -> {
                return values.get((String) args[0]);
            }
            case "increment" -> {
                String key = (String) args[0];
                long next = Long.parseLong(values.getOrDefault(key, "0")) + 1;
                values.put(key, String.valueOf(next));
                return next;
            }
            case "setIfAbsent" -> {
                String key = (String) args[0];
                if (values.containsKey(key)) {
                    return Boolean.FALSE;
                }
                values.put(key, (String) args[1]);
                return Boolean.TRUE;
            }
            default -> {
                return null;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Object handleHash(String method, Object[] args) {
        switch (method) {
            case "putAll" -> {
                Map<String, String> target = hashes.computeIfAbsent((String) args[0],
                        k -> new LinkedHashMap<>());
                target.putAll((Map<String, String>) args[1]);
                return null;
            }
            case "put" -> {
                hashes.computeIfAbsent((String) args[0], k -> new LinkedHashMap<>())
                        .put((String) args[1], (String) args[2]);
                return null;
            }
            case "entries" -> {
                Map<String, String> target = hashes.get((String) args[0]);
                return target == null ? Map.of() : new LinkedHashMap<>(target);
            }
            case "get" -> {
                Map<String, String> target = hashes.get((String) args[0]);
                return target == null ? null : target.get((String) args[1]);
            }
            case "hasKey" -> {
                Map<String, String> target = hashes.get((String) args[0]);
                return target != null && target.containsKey((String) args[1]);
            }
            default -> {
                return null;
            }
        }
    }

    private Object handleSet(String method, Object[] args) {
        switch (method) {
            case "add" -> {
                Set<String> target = sets.computeIfAbsent((String) args[0], k -> new HashSet<>());
                long added = 0;
                for (String member : members(args[1])) {
                    if (target.add(member)) {
                        added++;
                    }
                }
                return added;
            }
            case "members" -> {
                Set<String> target = sets.get((String) args[0]);
                return target == null ? Set.of() : new HashSet<>(target);
            }
            case "isMember" -> {
                Set<String> target = sets.get((String) args[0]);
                return target != null && target.contains(String.valueOf(args[1]));
            }
            case "remove" -> {
                Set<String> target = sets.get((String) args[0]);
                long removed = 0;
                if (target != null) {
                    for (String member : members(args[1])) {
                        if (target.remove(member)) {
                            removed++;
                        }
                    }
                }
                return removed;
            }
            default -> {
                return null;
            }
        }
    }

    /** 可变参数在反射里可能是数组，也可能是单值；两种形态都要认。 */
    private static String[] members(Object raw) {
        if (raw instanceof Object[] array) {
            String[] out = new String[array.length];
            for (int i = 0; i < array.length; i++) {
                out[i] = String.valueOf(array[i]);
            }
            return out;
        }
        return new String[]{String.valueOf(raw)};
    }

    // ------------------------------------------------------------------ 键操作

    @Override
    public Boolean hasKey(String key) {
        return values.containsKey(key) || hashes.containsKey(key) || sets.containsKey(key);
    }

    @Override
    public Boolean delete(String key) {
        boolean removed = values.remove(key) != null;
        removed |= hashes.remove(key) != null;
        removed |= sets.remove(key) != null;
        ttlSeconds.remove(key);
        return removed;
    }

    @Override
    public Boolean expire(String key, long timeout, TimeUnit unit) {
        ttlSeconds.put(key, unit.toSeconds(timeout));
        return Boolean.TRUE;
    }

    @Override
    public Long getExpire(String key) {
        return ttlSeconds.get(key);
    }

    @Override
    public ValueOperations<String, String> opsForValue() {
        return valueOps;
    }

    @Override
    public HashOperations<String, String, String> opsForHash() {
        return hashOps;
    }

    @Override
    public SetOperations<String, String> opsForSet() {
        return setOps;
    }

    // ------------------------------------------------------------------ 断言辅助

    public StringRedisTemplate get() {
        return this;
    }

    public String value(String key) {
        return values.get(key);
    }

    public Set<String> setMembers(String key) {
        Set<String> target = sets.get(key);
        return target == null ? Set.of() : Set.copyOf(target);
    }

    public Map<String, String> hash(String key) {
        Map<String, String> target = hashes.get(key);
        return target == null ? Map.of() : Map.copyOf(target);
    }

    public Collection<String> allKeys() {
        Set<String> keys = new HashSet<>();
        keys.addAll(values.keySet());
        keys.addAll(hashes.keySet());
        keys.addAll(sets.keySet());
        return keys;
    }
}
