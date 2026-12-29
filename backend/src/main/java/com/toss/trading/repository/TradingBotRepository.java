package com.toss.trading.repository;

import com.toss.trading.domain.TradingBot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface TradingBotRepository extends JpaRepository<TradingBot, Long> {
    List<TradingBot> findByActive(boolean active);
    Optional<TradingBot> findByStockCode(String stockCode);

    /** 상태 메시지만 갱신합니다. 엔티티 전체를 저장하면 그사이 사용자가 끈 봇이 다시 켜질 수 있습니다. */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update TradingBot b set b.statusMessage = :message where b.id = :id and b.active = true")
    int updateStatusIfActive(@org.springframework.data.repository.query.Param("id") Long id,
                             @org.springframework.data.repository.query.Param("message") String message);
}
