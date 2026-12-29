package com.inshot.hx.myhelper.file.persistence;

import com.inshot.hx.myhelper.entity.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StoredFileRepository extends JpaRepository<StoredFile, Long> {

    /** 校验到关联提交之间，防止文件被并发删除或修改状态。 */
    @Lock(LockModeType.PESSIMISTIC_READ)
    List<StoredFile> findByUserAndFileIdIn(User user, List<UUID> fileIds);

    Optional<StoredFile> findByFileIdAndUser_IdAndStatus(
            UUID fileId,
            String userId,
            FileStatus status
    );

    List<StoredFile> findByUser_IdAndFileIdInAndStatus(
            String userId,
            List<UUID> fileIds,
            FileStatus status
    );
}
