package com.geofence.telemetry.observability;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestCorrelationFilterTest {

    @AfterEach
    void cleanupMdc() {
        MDC.clear();
    }

    @Test
    void propagatesValidRequestIdAndClearsMdc() throws Exception {
        RequestCorrelationFilter filter = new RequestCorrelationFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/health");
        request.addHeader(RequestCorrelationFilter.REQUEST_ID_HEADER, "req-abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain =
                (req, res) -> {
                    assertThat(MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID))
                            .isEqualTo("req-abc-123");
                    assertThat(MDC.get(RequestCorrelationFilter.MDC_INSTANCE_ID)).isNotBlank();
                    MDC.put(RequestCorrelationFilter.MDC_USER, "op01");
                };

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(RequestCorrelationFilter.REQUEST_ID_HEADER))
                .isEqualTo("req-abc-123");
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void replacesUnsafeOrMissingRequestIdWithUuid() throws Exception {
        RequestCorrelationFilter filter = new RequestCorrelationFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/health");
        request.addHeader(RequestCorrelationFilter.REQUEST_ID_HEADER, "bad\nheader");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {});

        String echoed = response.getHeader(RequestCorrelationFilter.REQUEST_ID_HEADER);
        assertThat(echoed).isNotBlank().isNotEqualTo("bad\nheader");
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }
}
