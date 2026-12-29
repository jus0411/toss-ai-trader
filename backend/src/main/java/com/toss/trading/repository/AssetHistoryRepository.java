package com.toss.trading.repository;

import com.toss.trading.domain.AssetHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface AssetHistoryRepository extends JpaRepository<AssetHistory, Long> {
    List<AssetHistory> findAllByOrderByRecordTimeAscIdAsc();
    Optional<AssetHistory> findFirstByOrderByRecordTimeDescIdDesc();
}
