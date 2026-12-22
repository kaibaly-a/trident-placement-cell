package com.trident.placement.service.student;

import com.trident.placement.dto.student.StudentProfileDtos.Completion;
import com.trident.placement.dto.student.StudentProfileDtos.CompletionItem;
import com.trident.placement.service.student.ProfileCompletionCalculator.Facts;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ProfileCompletionCalculatorTest {

    @Test
    void weightsAddUpToOneHundred() {
        Completion c = ProfileCompletionCalculator.compute(new Facts(false, false, false, false, false, 0, 0, false, false, false));
        assertEquals(100, c.getItems().stream().mapToInt(CompletionItem::getWeight).sum());
        assertEquals(0, c.getPercent());
    }

    @Test
    void completeProfileIsOneHundred() {
        Completion c = ProfileCompletionCalculator.compute(new Facts(true, true, true, true, true, 3, 1, true, true, true));
        assertEquals(100, c.getPercent());
        assertFalse(c.getItems().stream().anyMatch(i -> !i.isDone()));
    }

    @Test
    void partialProfileCountsOnlyWhatIsSaved() {
        // phone + CGPA + school marks (college data) + resume
        Completion c = ProfileCompletionCalculator.compute(new Facts(false, true, false, true, true, 2, 0, true, false, false));
        assertEquals(5 + 10 + 10 + 20, c.getPercent());
        // two technical skills are not enough for the skills item
        assertFalse(c.getItems().stream().filter(i -> i.getKey().equals("technicalSkills")).findFirst().orElseThrow().isDone());
    }
}
