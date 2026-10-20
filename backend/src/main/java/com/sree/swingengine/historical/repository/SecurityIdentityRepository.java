package com.sree.swingengine.historical.repository;

import com.sree.swingengine.historical.entity.SecurityIdentity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface SecurityIdentityRepository extends JpaRepository<SecurityIdentity, UUID> {}
