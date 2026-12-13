package com.neocat.spring.feign;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import com.neocat.client.NeoCat;
import com.neocat.client.RemoteCallHandle;
import com.neocat.client.Transaction;
import com.neocat.spring.instrumentation.InstrumentationSupport;
import feign.Client;
import feign.MethodMetadata;
import feign.Request;
import feign.RequestTemplate;
import feign.Response;
import feign.Target;

/**
 * OpenFeign {@link Client} 包装器：
 *
 * <ol>
 *   <li>先创建带下游元信息的 {@code TRANSACTION(category="CALL", callType="HTTP", name="METHOD /template")}；</li>
 *   <li>再通过 {@link NeoCat#injectTrace} 注入 W3C {@code traceparent}（及透传 {@code tracestate}）；</li>
 *   <li>记录下游地址、HTTP 状态码与异常堆栈，监控异常全吞不改变业务调用结果。</li>
 * </ol>
 */
public final class NeoCatFeignClient implements Client {

    private static final String CALL_TYPE = "HTTP";

    private static final int MAX_NAME_LENGTH = 256;

    private final Client delegate;

    public NeoCatFeignClient(Client delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public Response execute(Request request, Request.Options options) throws IOException {
        if (Objects.isNull(request)) {
            return delegate.execute(request, options);
        }
        String downstreamService = resolveDownstreamService(request);
        String downstreamAddress = InstrumentationSupport.extractHostPort(request.url());
        String callName = resolveCallName(request);
        RemoteCallHandle call = NeoCat.newRemoteCall(downstreamService, CALL_TYPE, callName);
        if (!downstreamAddress.isBlank()) {
            call.setDownstreamAddress(downstreamAddress);
        }
        Request outbound = enrichHeaders(request);
        try {
            Response response = delegate.execute(outbound, options);
            if (Objects.nonNull(response)) {
                call.addTag("http.status", Integer.toString(response.status()));
                if (response.status() >= 400) {
                    call.setStatus(Transaction.FAILURE);
                }
            }
            return response;
        } catch (IOException | RuntimeException | Error ex) {
            call.setStatus(ex);
            throw ex;
        } finally {
            call.complete();
        }
    }

    private static Request enrichHeaders(Request request) {
        try {
            Map<String, Collection<String>> headers = new LinkedHashMap<>();
            if (Objects.nonNull(request.headers())) {
                for (Map.Entry<String, Collection<String>> entry : request.headers().entrySet()) {
                    if (Objects.nonNull(entry.getKey()) && Objects.nonNull(entry.getValue())) {
                        headers.put(entry.getKey(), new ArrayList<>(entry.getValue()));
                    }
                }
            }
            boolean[] mutated = new boolean[] { false };
            NeoCat.injectTrace((key, value) -> {
                headers.put(key, Collections.singletonList(value));
                mutated[0] = true;
            });
            if (!mutated[0]) {
                return request;
            }
            return Request.create(
                    request.httpMethod(),
                    request.url(),
                    headers,
                    request.body(),
                    request.charset(),
                    request.requestTemplate());
        } catch (Throwable ignored) {
            return request;
        }
    }

    private static String resolveDownstreamService(Request request) {
        RequestTemplate template = request.requestTemplate();
        if (Objects.nonNull(template)) {
            Target<?> target = template.feignTarget();
            if (Objects.nonNull(target) && Objects.nonNull(target.name()) && !target.name().isBlank()) {
                return target.name().trim();
            }
        }
        String hostPort = InstrumentationSupport.extractHostPort(request.url());
        return hostPort.isBlank() ? "unknown" : hostPort;
    }

    private static String resolveCallName(Request request) {
        String method = Objects.nonNull(request.httpMethod()) ? request.httpMethod().name() : "HTTP";
        String path = resolveRoutePath(request);
        return InstrumentationSupport.truncate(method + " " + path, MAX_NAME_LENGTH);
    }

    private static String resolveRoutePath(Request request) {
        RequestTemplate template = request.requestTemplate();
        if (Objects.nonNull(template)) {
            MethodMetadata metadata = template.methodMetadata();
            if (Objects.nonNull(metadata) && Objects.nonNull(metadata.template())) {
                String pattern = stripQuery(metadata.template().path());
                if (!pattern.isBlank()) {
                    return normalizePath(pattern);
                }
            }
            String templatePath = stripQuery(template.path());
            if (!templatePath.isBlank()) {
                return normalizePath(templatePath);
            }
        }
        try {
            URI uri = URI.create(request.url());
            String path = uri.getPath();
            if (Objects.nonNull(path) && !path.isBlank()) {
                return normalizePath(path);
            }
        } catch (IllegalArgumentException ignored) {
            // 非标准 URL 兜底
        }
        return "/";
    }

    private static String stripQuery(String path) {
        if (Objects.isNull(path)) {
            return "";
        }
        int query = path.indexOf('?');
        return query < 0 ? path.trim() : path.substring(0, query).trim();
    }

    private static String normalizePath(String path) {
        return path.startsWith("/") ? path : "/" + path;
    }
}
