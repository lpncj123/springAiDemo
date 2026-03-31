package cn.lp.springaidemo.repository;

import cn.lp.springaidemo.entity.ConversationEntity;
import cn.lp.springaidemo.entity.MessageEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface MessageRepository extends JpaRepository<MessageEntity, Long> {
    List<MessageEntity> findByConversationIdOrderByCreateTimeAsc(String conversationId);

    void deleteByConversationId(String conversationId);

}