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

@Repository 
public interface ConversationRepository extends JpaRepository<Conversation, Long> {
    // 这里可以添加自定义的查询方法，例如根据用户ID查询对话列表等
    
    List<Conversation> findConversationByUser_Id(String userid);

    /** 同一会话的消息写入串行分配序号，锁仅在保存事务期间持有。 */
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
            where c.id = :id and c.deleted = false and c.title = :defaultTitle
            """)
    int updateDefaultTitle(@Param("id") Long id, @Param("defaultTitle") String defaultTitle,
                           @Param("title") String title);

    @Modifying
    @Query(value = "update conversation set busy = true where id = :id and busy = false and deleted = false",
            nativeQuery = true)
    int acquireChat(@Param("id") Long id);

    @Modifying
    @Query(value = "update conversation set busy = false where id = :id", nativeQuery = true)
    void releaseChat(@Param("id") Long id);
}
