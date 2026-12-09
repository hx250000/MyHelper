package com.inshot.hx.myhelper.chat.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface HistoryTurnEmbeddingRepository extends JpaRepository<HistoryTurnEmbedding, Long> {
}
