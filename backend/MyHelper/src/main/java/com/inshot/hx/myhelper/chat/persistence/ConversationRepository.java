package com.inshot.hx.myhelper.chat.persistence;

import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository 
public interface ConversationRepository extends JpaRepository<Conversation, Long> {
    List<Conversation> findByUser_IdAndDeletedFalse(String userId);

    /** 锁住会话行，在同一事务内检查状态后抢占、写消息、改名或软删除。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Conversation c where c.id = :id")
    Optional<Conversation> findByIdForUpdate(@Param("id") Long id);

    @Query("""
            select count(c) > 0 from Conversation c
            where c.id = :id and c.deleted = false and c.title = :defaultTitle
              and not exists (
                  select 1 from Message m where m.conversation = c and m.sequence < :replySequence
                    and m.role = :assistantRole and m.status = :completedStatus
              )
            """)
    boolean needsTitle(@Param("id") Long id, @Param("replySequence") long replySequence,
                       @Param("defaultTitle") String defaultTitle, @Param("assistantRole") MessageRole assistantRole,
                       @Param("completedStatus") MessageStatus completedStatus);

    @Modifying
    @Query("""
            update Conversation c set c.title = :title
            where c.id = :id and c.deleted = false
            """)
    int updateTitle(@Param("id") Long id,
                    @Param("title") String title);

    @Transactional
    @Modifying
    @Query("""
        update Conversation c set c.title = :title
        where c.id = :id and c.deleted = false and c.title = :defaultTitle
        """)
    int updateGeneratedTitle(@Param("id") Long id,
                             @Param("title") String title,
                             @Param("defaultTitle") String defaultTitle);

    @Modifying
    @Query(value = "update conversation set busy = true where id = :id and busy = false and deleted = false",
            nativeQuery = true)
    int acquireChat(@Param("id") Long id);

    @Modifying
    @Query(value = "update conversation set busy = false where id = :id", nativeQuery = true)
    void releaseChat(@Param("id") Long id);
}
