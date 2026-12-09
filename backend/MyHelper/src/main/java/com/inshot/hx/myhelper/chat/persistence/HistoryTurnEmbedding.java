package com.inshot.hx.myhelper.chat.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/** Recomputable cache, with one current vector per saved assistant reply. */
@Getter
@Entity
@Table(name = "history_turn_embedding")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class HistoryTurnEmbedding {

    @Id
    @Column(name = "assistant_message_id")
    private Long assistantMessageId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assistant_message_id", insertable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_history_turn_embedding_reply"))
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Message assistantMessage;

    @Column(name = "input_fingerprint", nullable = false, length = 64)
    private String inputFingerprint;

    @Lob
    @Column(name = "embedding", nullable = false, columnDefinition = "BLOB")
    private byte[] embedding;

    public HistoryTurnEmbedding(Long assistantMessageId, String inputFingerprint, byte[] embedding) {
        this.assistantMessageId = assistantMessageId;
        this.inputFingerprint = inputFingerprint;
        this.embedding = embedding;
    }
}
