package com.gymvip.repository;

import com.gymvip.entity.UserPreferenceEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface UserPreferenceRepository extends JpaRepository<UserPreferenceEntity, UUID> {
}
