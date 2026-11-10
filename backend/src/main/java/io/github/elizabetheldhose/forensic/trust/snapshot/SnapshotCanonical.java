package io.github.elizabetheldhose.forensic.trust.snapshot;

import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.LineRow;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.SnapshotRow;

import java.util.Comparator;
import java.util.List;

/**
 * Canonical form of a snapshot; {@code snapshot_hash = SHA-256(UTF-8 of it)}.
 *
 * <pre>
 * limely-snapshot-v1
 * snapshotId=&lt;uuid&gt;
 * userId=&lt;id&gt;
 * createdAt=&lt;yyyy-MM-ddTHH:mm:ss.SSSSSSZ&gt;
 * currency=INR
 * line=&lt;productId&gt;|&lt;productSlug&gt;|&lt;sellerId&gt;|&lt;categorySlug&gt;|&lt;quantity&gt;|&lt;unitPricePaise&gt;   (one per line, by productId)
 * itemTotalPaise=&lt;n&gt;
 * deliveryFeePaise=&lt;n&gt;
 * handlingFeePaise=&lt;n&gt;
 * totalPaise=&lt;n&gt;
 * </pre>
 *
 * Lines are joined with {@code \n}, with no trailing newline.
 */
public final class SnapshotCanonical {
    private SnapshotCanonical() {
    }

    public static String canonical(SnapshotRow s, List<LineRow> lines) {
        StringBuilder out = new StringBuilder("limely-snapshot-v1\n");
        out.append("snapshotId=").append(s.id()).append('\n');
        out.append("userId=").append(s.userId()).append('\n');
        out.append("createdAt=").append(UtcMicros.format(s.createdAt())).append('\n');
        out.append("currency=").append(s.currency()).append('\n');
        lines.stream().sorted(Comparator.comparingLong(LineRow::productId)).forEach(line -> out.append("line=")
                .append(line.productId()).append('|').append(line.productSlug()).append('|')
                .append(line.sellerId()).append('|').append(line.categorySlug()).append('|')
                .append(line.quantity()).append('|').append(line.unitPricePaise()).append('\n'));
        out.append("itemTotalPaise=").append(s.itemTotalPaise()).append('\n');
        out.append("deliveryFeePaise=").append(s.deliveryFeePaise()).append('\n');
        out.append("handlingFeePaise=").append(s.handlingFeePaise()).append('\n');
        out.append("totalPaise=").append(s.totalPaise());
        return out.toString();
    }

    public static byte[] hash(SnapshotRow s, List<LineRow> lines) {
        return Hashing.sha256(canonical(s, lines));
    }
}
