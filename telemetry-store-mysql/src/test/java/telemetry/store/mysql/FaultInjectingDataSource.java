package telemetry.store.mysql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

/**
 * Wraps a DataSource so that statements whose SQL contains {@code fragment} fail with the given vendor error code,
 * {@code failures} times in total. The failure replaces the execution, so the transaction stays open and the store must
 * roll it back, as it would after a real deadlock.
 */
final class FaultInjectingDataSource {

    private FaultInjectingDataSource() {
    }

    static DataSource failing(DataSource delegate, String fragment, int failures, int vendorCode, String sqlState) {
        AtomicInteger remaining = new AtomicInteger(failures);
        return proxy(DataSource.class, delegate, (method, args, target) -> {
            Object result = invoke(method, target, args);
            if (method.getName().equals("getConnection") && result instanceof Connection connection) {
                return proxy(Connection.class, connection, (m, a, t) -> {
                    Object value = invoke(m, t, a);
                    if (m.getName().equals("prepareStatement") && a != null && a.length > 0
                            && a[0] instanceof String sql && sql.contains(fragment)
                            && value instanceof PreparedStatement statement) {
                        return proxy(PreparedStatement.class, statement, (sm, sa, st) -> {
                            if (sm.getName().startsWith("execute") && remaining.getAndDecrement() > 0) {
                                throw new SQLException("injected failure", sqlState, vendorCode);
                            }
                            return invoke(sm, st, sa);
                        });
                    }
                    return value;
                });
            }
            return result;
        });
    }

    /** A DataSource that always hands out {@code connection}; closing it is a no-op, so state can be inspected after use. */
    static DataSource sharingOneConnection(Connection connection) {
        return proxy(DataSource.class, connection, (method, args, target) -> {
            if (method.getName().equals("getConnection")) {
                return proxy(Connection.class, connection,
                        (m, a, t) -> m.getName().equals("close") ? null : invoke(m, t, a));
            }
            return invoke(method, target, args);
        });
    }

    @FunctionalInterface
    private interface Behaviour {
        Object handle(Method method, Object[] args, Object target) throws Throwable;
    }

    private static <T> T proxy(Class<T> type, Object target, Behaviour behaviour) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return invoke(method, target, args);
            }
            return behaviour.handle(method, args, target);
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
