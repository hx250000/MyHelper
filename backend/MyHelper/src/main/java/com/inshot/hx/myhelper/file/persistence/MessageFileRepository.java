package com.inshot.hx.myhelper.file.persistence;

import com.inshot.hx.myhelper.chat.persistence.Conversation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface MessageFileRepository extends JpaRepository<MessageFile, Long> {

    /** 展示历史时一次读取整个会话的附件，避免逐条消息查询。 */
    @Query("""
            select link from MessageFile link
            join link.message m join fetch link.file f
            where m.conversation = :conversation
              and f.user = m.conversation.user
            order by m.id, link.sortOrder
            """)
    List<MessageFile> findForHistory(@Param("conversation") Conversation conversation);
}
