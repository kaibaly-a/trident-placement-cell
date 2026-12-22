package com.trident.placement.service.student;

import com.trident.placement.dto.student.StudentProfileDtos.Completion;
import com.trident.placement.dto.student.StudentProfileDtos.CompletionItem;

import java.util.ArrayList;
import java.util.List;

/**
 * Profile completion, computed on the server from saved data only. The weights add up to 100.
 * The page shows the result as returned, so frontend and backend can never disagree.
 */
public final class ProfileCompletionCalculator {

    /** Facts the score is computed from. */
    public record Facts(boolean hasPhoto, boolean hasPhone, boolean hasLocation, boolean hasCgpa,
                        boolean hasSchoolMarks, int technicalSkills, int softSkills, boolean hasResume,
                        boolean hasLinkedin, boolean hasGithubOrPortfolio) {
    }

    public static final int MIN_TECHNICAL_SKILLS = 3;

    private ProfileCompletionCalculator() {
    }

    public static Completion compute(Facts f) {
        List<CompletionItem> items = new ArrayList<>();
        items.add(item("photo", "Profile photo", 10, f.hasPhoto(), true, "Upload a clear photo (JPG or PNG)."));
        items.add(item("phone", "Phone number", 5, f.hasPhone(), false, "Recorded by the college. Contact the TPO office to update it."));
        items.add(item("location", "Current location", 5, f.hasLocation(), true, "Add your current city."));
        items.add(item("cgpa", "Current CGPA", 10, f.hasCgpa(), true, "Use Refresh in the CGPA section to fetch your result."));
        items.add(item("school", "10th and 12th marks", 10, f.hasSchoolMarks(), false, "Recorded by the college. Contact the TPO office if missing."));
        items.add(item("technicalSkills", "At least " + MIN_TECHNICAL_SKILLS + " technical skills", 15,
                f.technicalSkills() >= MIN_TECHNICAL_SKILLS, true, "Add the technologies you know well."));
        items.add(item("softSkills", "At least 1 soft skill", 5, f.softSkills() >= 1, true, "Add a soft skill such as communication."));
        items.add(item("resume", "Resume (PDF)", 20, f.hasResume(), true, "Upload your latest resume as a PDF."));
        items.add(item("linkedin", "LinkedIn profile", 10, f.hasLinkedin(), true, "Add your LinkedIn profile link."));
        items.add(item("github", "GitHub or portfolio", 10, f.hasGithubOrPortfolio(), true, "Add your GitHub or portfolio link."));

        int percent = items.stream().filter(CompletionItem::isDone).mapToInt(CompletionItem::getWeight).sum();
        return Completion.builder().percent(Math.min(100, percent)).items(items).build();
    }

    private static CompletionItem item(String key, String label, int weight, boolean done, boolean studentCanFix, String hint) {
        return CompletionItem.builder().key(key).label(label).weight(weight).done(done)
                .studentCanFix(studentCanFix).hint(hint).build();
    }
}
