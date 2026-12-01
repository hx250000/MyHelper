package com.inshot.hx.myhelper.entity;

import com.inshot.hx.myhelper.entity.converter.KnowledgeVisibilityConverter;
import com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

import java.util.Objects;

/** 以用户 ID 作为主键，每个用户最多拥有一个知识库。 */
@Getter
@Entity
@Table(name = "knowledge_base", check = @CheckConstraint(
        name = "ck_knowledge_base_visibility", constraint = "visibility in ('private', 'public')"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class KnowledgeBase extends BaseTimeEntity {

    @Id
    @Column(name = "user_id", length = 16)
    private String userId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_knowledge_base_user"))
    private User user;

    @Convert(converter = KnowledgeVisibilityConverter.class)
    @Column(name = "visibility", length = 7, nullable = false)
    @ColumnDefault("'private'")
    private KnowledgeVisibility visibility = KnowledgeVisibility.PRIVATE;

    public KnowledgeBase(User user) {
        this.user = Objects.requireNonNull(user, "知识库所属用户不能为空");
    }

    public void setVisibility(KnowledgeVisibility visibility) {
        this.visibility = Objects.requireNonNull(visibility, "知识库可见性不能为空");
    }
}
