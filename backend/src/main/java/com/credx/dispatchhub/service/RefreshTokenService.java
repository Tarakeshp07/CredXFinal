package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.RefreshTokenProperties;
import com.credx.dispatchhub.entity.RefreshToken;
import com.credx.dispatchhub.entity.User;
import com.credx.dispatchhub.exception.InvalidRefreshTokenException;
import com.credx.dispatchhub.repository.RefreshTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Issues, rotates and revokes refresh tokens.
 *
 * <p>Tokens are opaque random strings rather than JWTs precisely so they can be
 * revoked: a stateless refresh JWT would remain valid until expiry no matter
 * what the server wanted.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RefreshTokenService {

    private static final int TOKEN_BYTES = 32; // 256 bits

    private final RefreshTokenRepository refreshTokenRepository;
    private final RefreshTokenProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();

    /** The raw token is returned exactly once, at issue time; only its hash is stored. */
    public record IssuedToken(String rawToken, Instant expiresAt) {
    }

    @Transactional
    public IssuedToken issue(User user) {
        return persist(user, UUID.randomUUID().toString());
    }

    /**
     * Validates and rotates a refresh token.
     *
     * <p>Rotation means the presented token is single-use. Combined with the
     * reuse check below, that turns a stolen-and-replayed token into a detected
     * event rather than a silent parallel session.
     */
    // noRollbackFor is load-bearing: the reuse-detection branch revokes the
    // token family and THEN throws. Under the default rollback-on-RuntimeException
    // behaviour that revocation would be undone by the very exception that
    // signals the attack, leaving the stolen family live.
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public RotationResult rotate(String rawToken) {
        RefreshToken stored = refreshTokenRepository.findByTokenHashForUpdate(hash(rawToken))
                .orElseThrow(InvalidRefreshTokenException::new);

        if (stored.isRevoked()) {
            // Already rotated once. Either an attacker is replaying a stolen
            // token or the legitimate client is, and we cannot tell which - so
            // burn the whole family and force a fresh sign-in.
            log.warn("Refresh token reuse detected for family {} (user id {}); revoking family",
                    stored.getFamilyId(), stored.getUser().getId());
            // Must run in THIS transaction, not a REQUIRES_NEW one: the lookup
            // above holds a pessimistic row lock, so a second transaction
            // updating the same family would block on it and deadlock.
            // noRollbackFor (below and on AuthService.refresh) is what lets the
            // revocation survive the exception we throw next.
            refreshTokenRepository.revokeFamily(stored.getFamilyId());
            throw new InvalidRefreshTokenException();
        }

        if (stored.isExpired()) {
            throw new InvalidRefreshTokenException();
        }

        stored.setRevoked(true);
        refreshTokenRepository.save(stored);

        IssuedToken next = persist(stored.getUser(), stored.getFamilyId());
        return new RotationResult(stored.getUser(), next);
    }

    public record RotationResult(User user, IssuedToken token) {
    }

    /**
     * Revokes a token on logout. Deliberately silent about unknown tokens: a
     * distinguishable response would let an attacker probe token validity here
     * without the rate limits and rotation semantics of the refresh endpoint.
     */
    @Transactional
    public void revoke(String rawToken) {
        Optional<RefreshToken> stored = refreshTokenRepository.findByTokenHash(hash(rawToken));
        stored.ifPresent(token -> {
            token.setRevoked(true);
            refreshTokenRepository.save(token);
        });
    }

    @Transactional
    public void revokeAllForUser(Long userId) {
        refreshTokenRepository.revokeAllForUser(userId);
    }

    /** Keeps the table from growing without bound. Requires @EnableScheduling. */
    @Scheduled(cron = "0 0 3 * * *")
    @Transactional
    public void purgeExpired() {
        int deleted = refreshTokenRepository.deleteExpired(Instant.now());
        if (deleted > 0) {
            log.info("Purged {} expired refresh tokens", deleted);
        }
    }

    public long getExpirationMs() {
        return properties.getExpirationMs();
    }

    private IssuedToken persist(User user, String familyId) {
        byte[] raw = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(raw);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);

        Instant expiresAt = Instant.now().plusMillis(properties.getExpirationMs());

        refreshTokenRepository.save(RefreshToken.builder()
                .user(user)
                .tokenHash(hash(rawToken))
                .familyId(familyId)
                .expiresAt(expiresAt)
                .revoked(false)
                .build());

        return new IssuedToken(rawToken, expiresAt);
    }

    private String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandated by the JDK spec; unreachable in practice.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
