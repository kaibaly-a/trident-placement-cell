package com.trident.placement.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class BputResultServiceTest {

    @Test
    void fetchAndCalculateCgpaUsesCgpaEndpointAndReadsJsonResult() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        BputResultService service = new BputResultService(restTemplate);
        ReflectionTestUtils.setField(service, "bputServiceUrl", "http://localhost:8081");

        server.expect(requestTo("http://localhost:8081/api/results/cgpa"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {
                          "startRegNo": "TEST-REG-1",
                          "endRegNo": "TEST-REG-1",
                          "startSession": "Odd-(2022-23)",
                          "endSession": "Even-(2026-27)",
                          "dob": "2000-01-01"
                        }
                        """))
                .andRespond(withSuccess(
                        "{\"startRegNo\":\"TEST-REG-1\",\"endRegNo\":\"TEST-REG-1\",\"cgpa\":7.88}",
                        MediaType.APPLICATION_JSON));

        BigDecimal cgpa = service.fetchAndCalculateCgpa(
                "TEST-REG-1", "2000-01-01", "Odd-(2022-23)", "Even-(2026-27)");

        assertEquals(new BigDecimal("7.88"), cgpa);
        server.verify();
    }

    @Test
    void fetchAndCalculateCgpaReturnsNullWhenResponseHasNoNumericCgpa() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        BputResultService service = new BputResultService(restTemplate);
        ReflectionTestUtils.setField(service, "bputServiceUrl", "http://localhost:8081");

        server.expect(requestTo("http://localhost:8081/api/results/cgpa"))
                .andRespond(withSuccess("{\"cgpa\":null}", MediaType.APPLICATION_JSON));

        assertNull(service.fetchAndCalculateCgpa(
                "TEST-REG-1", "2000-01-01", "Odd-(2022-23)", "Even-(2026-27)"));
        server.verify();
    }
}
