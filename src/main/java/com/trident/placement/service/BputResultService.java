package com.trident.placement.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class BputResultService {

    @Value("${bput.result.service.url}")
    private String bputServiceUrl;

    private final RestTemplate restTemplate;

    /**
     * Fetches student results from the BPUT result service
     * and reads the calculated CGPA.
     *
     * @param regdno   student registration number e.g. "2101289370"
     * @param dob      date of birth in YYYY-MM-DD format e.g. "2001-03-13"
     * @param startSession e.g. "Odd-(2022-23)"
     * @param endSession   e.g. "Even-(2024-25)"
     * @return calculated CGPA as BigDecimal, or null if fetch fails
     */
    public BigDecimal fetchAndCalculateCgpa(String regdno,
                                             String dob,
                                             String startSession,
                                             String endSession) {
        try {
            // Build request body
            Map<String, String> requestBody = new HashMap<>();
            requestBody.put("startRegNo",    regdno);
            requestBody.put("endRegNo",      regdno); // same — single student
            requestBody.put("startSession",  startSession);
            requestBody.put("endSession",    endSession);
            requestBody.put("dob",           dob);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<Map<String, String>> entity = new HttpEntity<>(requestBody, headers);

            ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                    bputServiceUrl + "/api/results/cgpa",
                    HttpMethod.POST,
                    entity,
                    new ParameterizedTypeReference<>() {}
            );

            Object cgpa = response.getBody() == null ? null : response.getBody().get("cgpa");
            if (response.getStatusCode() != HttpStatus.OK
                    || !(cgpa instanceof Number)) {
                log.warn("No CGPA returned from BPUT service for regdno: {}", regdno);
                return null;
            }

            return new BigDecimal(cgpa.toString());

        } catch (Exception e) {
            log.error("Failed to fetch BPUT results for regdno {}: {}", regdno, e.getMessage());
            return null;
        }
    }
}