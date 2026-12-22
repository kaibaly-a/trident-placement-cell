package com.trident.placement.repository;

import com.trident.placement.entity.PlacementStudentProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PlacementStudentProfileRepository extends JpaRepository<PlacementStudentProfile, String> {
}
