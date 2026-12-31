package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.StudentFilter;
import com.trident.placement.dto.tpo.StudentMgmtDtos.StudentSelection;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.placement.CurrentStaff;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** The Students list has no sign-in check of its own yet, so its resume and skill filters must have one. */
class TpoStudentFilterAccessTest {

    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final TpoStudentQueryService service = new TpoStudentQueryService(mock(StudentRepository.class), new CurrentStaff());

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "em", em);
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(0);
        when(query.getResultList()).thenReturn(List.of());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "me@example.edu", null, List.of(new SimpleGrantedAuthority(role))));
    }

    private static StudentFilter filter(String resume, String skills) {
        StudentFilter f = new StudentFilter();
        f.setResume(resume);
        f.setSkills(skills);
        return f;
    }

    @Test
    void onlyStaffCanFilterByResumeOrSkillInAnyRequest() {
        List<Consumer<StudentFilter>> requests = List.of(service::list, service::getStats, service::getBranchAnalytics,
                service::exportCsv, f -> {
                    StudentSelection s = new StudentSelection();
                    s.setSelectAllMatching(true);
                    s.setFilters(f);
                    service.summarize(s);
                });
        for (Runnable who : List.<Runnable>of(SecurityContextHolder::clearContext, () -> signIn("ROLE_STUDENT"))) {
            who.run();
            for (var request : requests) {
                assertThrows(ApiException.class, () -> request.accept(filter("NO", null)));
                assertThrows(ApiException.class, () -> request.accept(filter(null, "java")));
            }
        }
        verify(em, never()).createNativeQuery(anyString());
        service.list(filter("ALL", " ")); // the list itself works as before
    }

    @Test
    void skillsAreMatchedAsWholeWordsAndAllAreRequired() {
        signIn("ROLE_TPO");
        service.list(filter("YES", " Java , Full-Stack;java,, 100%_ "));
        verify(query).setParameter("skill0", "% java %");
        verify(query).setParameter("skill1", "% full stack %");
        verify(query).setParameter("skill2", "% 100\\%\\_ %");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(em).createNativeQuery(sql.capture());
        assertFalse(sql.getValue().toLowerCase().contains("full"), "skills are never put into the SQL text");
        assertThrows(IllegalArgumentException.class, () -> service.list(filter("MAYBE", null)));
        assertThrows(IllegalArgumentException.class, () -> service.list(filter(null, "a,b,c,d,e,f,g,h,i,j,k")));
    }
}
