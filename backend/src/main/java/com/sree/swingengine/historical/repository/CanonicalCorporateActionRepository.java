package com.sree.swingengine.historical.repository;
import com.sree.swingengine.historical.entity.CanonicalCorporateAction;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface CanonicalCorporateActionRepository extends JpaRepository<CanonicalCorporateAction,UUID>{
 Optional<CanonicalCorporateAction> findByCanonicalKey(String key);
}
