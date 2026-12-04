package com.voiceguard.worker;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WorkerHeartbeatRepository extends JpaRepository<WorkerHeartbeatEntity, String> {

    List<WorkerHeartbeatEntity> findAllByOrderByLastHeartbeatAtDesc();
}
