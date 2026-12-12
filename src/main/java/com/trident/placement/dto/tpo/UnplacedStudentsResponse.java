package com.trident.placement.dto.tpo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Response for GET /api/tpo/placement/unplaced */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UnplacedStudentsResponse {
    private Long passoutYear;
    private List<Long> availableYears;
    private long cohortSize;
    private List<UnplacedStudentDTO> students;
}
