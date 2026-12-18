package com.shop.identity.repo;

import com.shop.identity.domain.Entities.*;
import com.shop.identity.domain.repo.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"})
class IdentityRepositoryTest {
    @Autowired UserRepository users; @Autowired SessionRepository sessions; @Autowired SecurityEventRepository events; @Autowired ChallengeRepository challenges;

    private User user(String name, String email, String phone, String type, String status) {
        User u = new User(UUID.randomUUID()); u.setUsername(name); u.setEmail(email); u.setPhone(phone); u.setUserType(type); u.setStatus(status); return users.saveAndFlush(u);
    }

    @Test void lookupsAreCaseInsensitive() {
        user("Alice", "Alice@Example.com", "111", "CUSTOMER", "ACTIVE");
        assertThat(users.findByEmailIgnoreCaseAndDeletedAtIsNull("alice@example.COM")).isPresent();
        assertThat(users.findByUsernameIgnoreCaseAndDeletedAtIsNull("ALICE")).isPresent();
        assertThat(users.existsByEmailIgnoreCase("ALICE@EXAMPLE.COM")).isTrue();
        assertThat(users.existsByUsernameIgnoreCase("alice")).isTrue();
        assertThat(users.existsByPhone("111")).isTrue(); assertThat(users.existsByPhone("222")).isFalse();
    }
    @Test void softDeletedUsersAreInvisibleToLoginLookupsAndSearch() {
        User u = user("bob", "bob@x.com", null, "CUSTOMER", "ACTIVE"); u.setDeletedAt(Instant.now()); users.saveAndFlush(u);
        assertThat(users.findByEmailIgnoreCaseAndDeletedAtIsNull("bob@x.com")).isEmpty(); assertThat(users.findByUsernameIgnoreCaseAndDeletedAtIsNull("bob")).isEmpty();
        assertThat(users.search("", "", "%", PageRequest.of(0, 10)).getContent()).isEmpty();
    }
    @Test void searchFiltersByTypeStatusAndTextAndPaginates() {
        user("carol", "carol@x.com", null, "CUSTOMER", "ACTIVE"); user("carl", "carl@x.com", null, "SELLER", "ACTIVE"); user("dave", "dave@x.com", null, "CUSTOMER", "SUSPENDED");
        assertThat(users.search("", "", "%", PageRequest.of(0, 10)).getTotalElements()).isEqualTo(3);
        assertThat(users.search("CUSTOMER", "", "%", PageRequest.of(0, 10)).getTotalElements()).isEqualTo(2);
        assertThat(users.search("CUSTOMER", "ACTIVE", "%", PageRequest.of(0, 10)).getContent()).extracting(User::getUsername).containsExactly("carol");
        assertThat(users.search("", "", "%car%", PageRequest.of(0, 10)).getTotalElements()).isEqualTo(2);
        assertThat(users.search("", "", "%nomatch%", PageRequest.of(0, 10)).getContent()).isEmpty();
        assertThat(users.search("", "", "%", PageRequest.of(0, 2)).getContent()).hasSize(2);
        assertThat(users.search("", "", "%", PageRequest.of(5, 2)).getContent()).isEmpty();
    }
    @Test void onlyLiveUnrevokedSessionsAreListed() {
        UUID uid = UUID.randomUUID();
        Session live = new Session(uid, "h1", Instant.now(), Instant.now().plusSeconds(600)), revoked = new Session(uid, "h2", Instant.now(), Instant.now().plusSeconds(600)), old = new Session(uid, "h3", Instant.now(), Instant.now().minusSeconds(5)), other = new Session(UUID.randomUUID(), "h4", Instant.now(), Instant.now().plusSeconds(600));
        revoked.setRevokedAt(Instant.now()); sessions.saveAllAndFlush(List.of(live, revoked, old, other));
        assertThat(sessions.findByUserIdAndRevokedAtIsNullAndExpiresAtAfter(uid, Instant.now())).extracting(Session::getRefreshTokenHash).containsExactly("h1");
    }
    @Test void sessionLookupByCurrentAndPreviousTokenHash() {
        Session s = new Session(UUID.randomUUID(), "cur", Instant.now(), Instant.now().plusSeconds(60)); s.setPreviousTokenHash("prev"); sessions.saveAndFlush(s);
        assertThat(sessions.findByRefreshTokenHash("cur")).isPresent(); assertThat(sessions.findByRefreshTokenHash("prev")).isEmpty();
        assertThat(sessions.findByPreviousTokenHash("prev")).isPresent(); assertThat(sessions.findByPreviousTokenHash("zzz")).isEmpty();
    }
    @Test void securityEventsAfterInstantAreReturnedOldestFirst() throws Exception {
        events.saveAndFlush(new SecurityEvent(UUID.randomUUID(), "A", "INFO")); Thread.sleep(5); Instant mark = Instant.now(); Thread.sleep(5);
        events.saveAndFlush(new SecurityEvent(UUID.randomUUID(), "B", "INFO")); Thread.sleep(5); events.saveAndFlush(new SecurityEvent(UUID.randomUUID(), "C", "INFO"));
        assertThat(events.findTop200ByCreatedAtAfterOrderByCreatedAtAsc(mark)).extracting(SecurityEvent::getEventType).containsExactly("B", "C");
    }
    @Test void challengePersistsStatusAndAttempts() {
        MfaChallenge c = challenges.saveAndFlush(new MfaChallenge(UUID.randomUUID(), "LOGIN", Instant.now().plusSeconds(60)));
        c.setAttempts(3); c.setStatus("FAILED"); challenges.saveAndFlush(c);
        assertThat(challenges.findById(c.getId())).get().satisfies(x -> { assertThat(x.getAttempts()).isEqualTo(3); assertThat(x.getStatus()).isEqualTo("FAILED"); assertThat(x.getUpdatedAt()).isNotNull(); });
    }
}
