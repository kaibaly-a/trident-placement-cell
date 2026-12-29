package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaRefreshRequest;
import com.trident.placement.entity.Student;
import com.trident.placement.repository.StudentRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CgpaRefreshJobServiceTest {

    @Test
    void runJobFetchesSeveralStudentsConcurrentlyAndTracksEveryResult() throws Exception {
        StudentRepository studentRepository = mock(StudentRepository.class);
        CgpaEligibilityService eligibilityService = mock(CgpaEligibilityService.class);
        ExecutorService executor = Executors.newFixedThreadPool(5);
        try {
            List<Student> students = List.of(
                    student("REG-1"), student("REG-2"), student("REG-3"),
                    student("REG-4"), student("REG-5"), student("REG-6"));
            when(studentRepository.findByDegreeYop(2026L)).thenReturn(students);

            CountDownLatch firstFiveStarted = new CountDownLatch(5);
            AtomicInteger activeRequests = new AtomicInteger();
            AtomicInteger maximumConcurrentRequests = new AtomicInteger();
            when(eligibilityService.fetchCgpaForStudent(any(Student.class))).thenAnswer(invocation -> {
                int active = activeRequests.incrementAndGet();
                maximumConcurrentRequests.accumulateAndGet(active, Math::max);
                firstFiveStarted.countDown();
                try {
                    assertTrue(firstFiveStarted.await(5, TimeUnit.SECONDS));
                    return new BigDecimal("7.50");
                } finally {
                    activeRequests.decrementAndGet();
                }
            });

            CgpaRefreshJobService service = new CgpaRefreshJobService(
                    studentRepository, eligibilityService, executor);
            CgpaRefreshRequest request = new CgpaRefreshRequest();
            request.setPassoutYear(2026L);
            String jobId = service.createJob(request, "test").getId();

            service.runJob(jobId);

            var completed = service.getJob(jobId);
            assertEquals(6, completed.getProcessed());
            assertEquals(6, completed.getSuccess());
            assertEquals(0, completed.getFailed());
            assertEquals(5, maximumConcurrentRequests.get());
            verify(eligibilityService, org.mockito.Mockito.times(6))
                    .storeCgpa(any(String.class), any(BigDecimal.class));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void failuresKeepTheOldCgpaSayWhyAndStopWhenBputIsDown() {
        StudentRepository studentRepository = mock(StudentRepository.class);
        CgpaEligibilityService eligibilityService = mock(CgpaEligibilityService.class);
        List<Student> students = java.util.stream.IntStream.range(0, 20).mapToObj(i -> student("REG-" + i)).toList();
        when(studentRepository.findByDegreeYop(2026L)).thenReturn(students);
        com.trident.placement.service.bput.BputException down = mock(com.trident.placement.service.bput.BputException.class);
        when(down.isUnavailable()).thenReturn(true);
        when(down.getMessage()).thenReturn("down");
        when(eligibilityService.fetchCgpaForStudent(any(Student.class)))
                .thenThrow(com.trident.placement.service.bput.BputException.student("no results")).thenThrow(down);

        CgpaRefreshJobService service = new CgpaRefreshJobService(studentRepository, eligibilityService, Runnable::run);
        CgpaRefreshRequest request = new CgpaRefreshRequest();
        request.setPassoutYear(2026L);
        String jobId = service.createJob(request, "test").getId();
        service.runJob(jobId);

        var job = service.getJob(jobId);
        assertEquals(20, job.getFailed());
        assertEquals("no results", job.getFailures().get(0).getReason());
        assertEquals("down", job.getFailures().get(5).getReason());
        assertTrue(job.getFailures().get(6).getReason().startsWith("Not tried"));
        verify(eligibilityService, org.mockito.Mockito.times(6)).fetchCgpaForStudent(any(Student.class));
        verify(eligibilityService, org.mockito.Mockito.never()).storeCgpa(any(), any());
    }

    private static Student student(String regdno) {
        return Student.builder()
                .regdno(regdno)
                .dob("2000-01-01")
                .admissionYear("2022")
                .build();
    }
}
