package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.overbooking.guarded.controller.RequestTraceFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestTraceFilterUnitTest {

    private final RequestTraceFilter filter = new RequestTraceFilter();

    @Test
    void preservesAndTrimsValidRequestIdSetsMdcDuringChainAndRemovesAfter() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/events/1/reservations");
        request.addHeader(RequestTraceFilter.HEADER_REQUEST_ID, "  trace-abc_1.2:3  ");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicBoolean chainCalled = new AtomicBoolean(false);
        AtomicReference<String> mdcRequestId = new AtomicReference<>();
        AtomicReference<String> mdcMethod = new AtomicReference<>();
        AtomicReference<String> mdcPath = new AtomicReference<>();

        FilterChain chain = (req, res) -> {
            chainCalled.set(true);
            mdcRequestId.set(MDC.get(RequestTraceFilter.MDC_REQUEST_ID));
            mdcMethod.set(MDC.get(RequestTraceFilter.MDC_HTTP_METHOD));
            mdcPath.set(MDC.get(RequestTraceFilter.MDC_HTTP_PATH));
        };

        MDC.put("unrelatedKey", "keepMe");
        try {
            filter.doFilter(request, response, chain);

            assertThat(chainCalled).isTrue();
            assertThat(response.getHeader(RequestTraceFilter.HEADER_REQUEST_ID)).isEqualTo("trace-abc_1.2:3");
            assertThat(mdcRequestId.get()).isEqualTo("trace-abc_1.2:3");
            assertThat(mdcMethod.get()).isEqualTo("POST");
            assertThat(mdcPath.get()).isEqualTo("/api/events/1/reservations");

            assertThat(MDC.get(RequestTraceFilter.MDC_REQUEST_ID)).isNull();
            assertThat(MDC.get(RequestTraceFilter.MDC_HTTP_METHOD)).isNull();
            assertThat(MDC.get(RequestTraceFilter.MDC_HTTP_PATH)).isNull();
            assertThat(MDC.get("unrelatedKey")).isEqualTo("keepMe");
        } finally {
            MDC.remove("unrelatedKey");
        }
    }

    @Test
    void resolveRequestIdAcceptsMaxLength64AndRejectsInvalidOrMissingHeaders() {
        String maxLenId = "a".repeat(64);
        assertThat(RequestTraceFilter.resolveRequestId(maxLenId)).isEqualTo(maxLenId);

        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId(null));
        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId(""));
        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId("   "));
        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId("a".repeat(65)));
        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId("bad id with spaces"));
        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId("inject\nline"));
        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId("quote\"id"));
        assertValidGeneratedUuid(RequestTraceFilter.resolveRequestId("slash/id"));
    }

    @Test
    void cleansUpTraceMdcKeysOnExceptionWhilePreservingUnrelatedMdcEntries() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/events/1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> observedRequestId = new AtomicReference<>();
        FilterChain failingChain = (req, res) -> {
            observedRequestId.set(MDC.get(RequestTraceFilter.MDC_REQUEST_ID));
            throw new ServletException("boom");
        };

        MDC.put("unrelatedKey", "survivesFailure");
        try {
            assertThatThrownBy(() -> filter.doFilter(request, response, failingChain))
                    .isInstanceOf(ServletException.class)
                    .hasMessage("boom");

            String echoedHeader = response.getHeader(RequestTraceFilter.HEADER_REQUEST_ID);
            assertValidGeneratedUuid(echoedHeader);
            assertThat(observedRequestId.get()).isEqualTo(echoedHeader);

            assertThat(MDC.get(RequestTraceFilter.MDC_REQUEST_ID)).isNull();
            assertThat(MDC.get(RequestTraceFilter.MDC_HTTP_METHOD)).isNull();
            assertThat(MDC.get(RequestTraceFilter.MDC_HTTP_PATH)).isNull();
            assertThat(MDC.get("unrelatedKey")).isEqualTo("survivesFailure");
        } finally {
            MDC.remove("unrelatedKey");
        }
    }

    private static void assertValidGeneratedUuid(String candidate) {
        assertThat(candidate).isNotBlank();
        assertThat(UUID.fromString(candidate)).isNotNull();
    }
}
