package com.adiossoftware.dockerbrowsermanager.repository;

import com.adiossoftware.dockerbrowsermanager.dto.ContainerItem;
import com.adiossoftware.dockerbrowsermanager.dto.ContainerResponse;
import com.adiossoftware.dockerbrowsermanager.dto.UpdateStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class SnapshotRepository {

    private static final Logger log = LoggerFactory.getLogger(SnapshotRepository.class);

    private record SnapshotRow(
            OffsetDateTime checkedAt,
            String containerId,
            String containerName,
            String image,
            String currentTag,
            String currentDigest,
            String newestTag,
            String newestDigest,
            String updateStatus,
            String status,
            String ports,
            String createdAt,
            String registryNote
    ) {
    }

    private final JdbcTemplate jdbcTemplate;

    public SnapshotRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ContainerResponse> findLatestCached(Duration ttl) {
        try {
            OffsetDateTime latest = jdbcTemplate.queryForObject(
                    "SELECT MAX(checked_at) FROM docker_container_snapshot",
                    OffsetDateTime.class);
            if (latest == null || latest.isBefore(OffsetDateTime.now().minus(ttl))) {
                return Optional.empty();
            }

            List<SnapshotRow> rows = jdbcTemplate.query("""
                            SELECT DISTINCT ON (container_id) *
                            FROM docker_container_snapshot
                            WHERE checked_at = ?
                            ORDER BY container_id, id DESC
                            """,
                    (rs, rowNum) -> readRow(rs), latest);
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            List<ContainerItem> items = rows.stream().map(SnapshotRepository::toItem).toList();
            return Optional.of(new ContainerResponse(items, latest.toString(), "cache", null));
        } catch (Exception e) {
            log.warn("Snapshot cache read failed, falling back to Docker: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public void saveSnapshots(OffsetDateTime checkedAt, List<ContainerItem> items) {
        String sql = """
                        INSERT INTO docker_container_snapshot
                        (checked_at, container_id, container_name, image, current_tag, current_digest,
                         newest_tag, newest_digest, update_status, status, ports, created_at, registry_note)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """;
        for (ContainerItem item : items) {
            jdbcTemplate.update(sql,
                    checkedAt,
                    item.id(),
                    item.name(),
                    item.image(),
                    item.currentTag(),
                    item.currentDigest(),
                    item.newestTag(),
                    item.newestDigest(),
                    item.updateStatus().name(),
                    item.status(),
                    item.ports(),
                    item.createdAt(),
                    item.registryNote());
        }
    }

    public int deleteOlderThan(Duration age) {
        return jdbcTemplate.update(
                "DELETE FROM docker_container_snapshot WHERE checked_at < ?",
                OffsetDateTime.now().minus(age));
    }

    private SnapshotRow readRow(ResultSet rs) throws SQLException {
        return new SnapshotRow(
                rs.getObject("checked_at", OffsetDateTime.class),
                rs.getString("container_id"),
                rs.getString("container_name"),
                rs.getString("image"),
                rs.getString("current_tag"),
                rs.getString("current_digest"),
                rs.getString("newest_tag"),
                rs.getString("newest_digest"),
                rs.getString("update_status"),
                rs.getString("status"),
                rs.getString("ports"),
                rs.getString("created_at"),
                rs.getString("registry_note")
        );
    }

    private static ContainerItem toItem(SnapshotRow row) {
        return new ContainerItem(
                row.containerId(),
                row.containerName(),
                row.image(),
                row.currentTag(),
                row.currentDigest(),
                row.newestTag(),
                row.newestDigest(),
                parseStatus(row.updateStatus()),
                row.status(),
                row.ports(),
                row.createdAt(),
                row.registryNote()
        );
    }

    private static UpdateStatus parseStatus(String value) {
        if (value == null || value.isBlank()) {
            return UpdateStatus.UNKNOWN;
        }
        try {
            return UpdateStatus.valueOf(value);
        } catch (IllegalArgumentException e) {
            return UpdateStatus.UNKNOWN;
        }
    }
}