package com.trident.placement.repository;

import com.trident.placement.entity.DriveChange;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface DriveChangeRepository extends JpaRepository<DriveChange, Long> {

    List<DriveChange> findByDriveIdOrderByCreatedAtDescIdAsc(Long driveId);
}
