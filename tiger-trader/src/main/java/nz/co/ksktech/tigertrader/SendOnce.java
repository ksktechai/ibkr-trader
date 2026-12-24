package nz.co.ksktech.tigertrader;

import com.tigerbrokers.stock.openapi.client.struct.enums.MethodName;
import com.tigerbrokers.stock.openapi.client.util.HttpUtils;
import okhttp3.Call;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.Buffer;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * An order goes over the network once. Tiger's library (2.7.7) never repeats an order itself, but the HTTP client inside it
 * does, unseen, when a connection drops after the request was sent: a local test server got the same request three times. Tiger
 * may have taken the first one, so a repeat could be a second order. Here the repeat fails instead, which the
 * {@link Executor} treats as "the order may exist". Questions, quotes and cancels may still be repeated.
 */
final class SendOnce implements Interceptor {

    private final Map<Call, Boolean> sent = Collections.synchronizedMap(new WeakHashMap<>());

    private SendOnce() {
    }

    /** Puts the guard into the library's one HTTP client. Call it before any order. */
    static synchronized void install() {
        OkHttpClient client = HttpUtils.client;
        if (client.networkInterceptors().stream().anyMatch(i -> i instanceof SendOnce)) return;
        HttpUtils.client = client.newBuilder().addNetworkInterceptor(new SendOnce()).build();
    }

    /** Runs for every attempt to put a request on the network, repeats included. */
    @Override
    public Response intercept(Chain chain) throws IOException {
        if (isOrder(chain.request()) && sent.put(chain.call(), true) != null) {
            throw new IOException("connection lost after the order was sent; not sent again");
        }
        return chain.proceed(chain.request());
    }

    private static boolean isOrder(Request r) throws IOException {
        if (r.body() == null) return false;
        Buffer copy = new Buffer();
        r.body().writeTo(copy);
        return copy.readUtf8().contains("\"" + MethodName.PLACE_ORDER.getValue() + "\"");
    }
}
