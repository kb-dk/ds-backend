package dk.kb.util.webservice;

import java.util.concurrent.Callable;

/**
 * Holds an OAuth2 token for a thread without a CXF message, such as a worker thread.
 * {@link Service2ServiceRequest#getOAuth2Token()} returns it when there is no CXF message.
 */
public final class TokenHolder {

    private static final ThreadLocal<String> TOKEN = new ThreadLocal<>();

    private TokenHolder() {
    }

    /**
     * @return the token set for the current thread, or null.
     */
    public static String get() {
        return TOKEN.get();
    }

    /**
     * Wrap a task so that it runs with the given token set for its thread. The token is removed when the task ends.
     *
     * @param token OAuth2 access token. May be null.
     * @param task  the task to run.
     * @return the wrapped task.
     */
    public static <T> Callable<T> withToken(String token, Callable<T> task) {
        return () -> {
            TOKEN.set(token);
            try {
                return task.call();
            } finally {
                TOKEN.remove();
            }
        };
    }
}
