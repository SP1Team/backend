package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.dto.*;
import lombok.RequiredArgsConstructor;
import org.jooq.*;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static cz.fit.cvut.seatlock.generated.Tables.APP_USER;

@Repository
@RequiredArgsConstructor
public class UserModerationRepository {
    private final DSLContext dsl;
    private static final cz.fit.cvut.seatlock.generated.tables.UserModerationAudit AUDIT = cz.fit.cvut.seatlock.generated.Tables.USER_MODERATION_AUDIT;
    private static final Field<UUID> ID = AUDIT.ID;
    private static final Field<UUID> TARGET = AUDIT.USER_ID;
    private static final Field<UUID> ACTOR = AUDIT.ACTOR_ID;
    private static final Field<String> ACTION = AUDIT.ACTION;
    private static final Field<String> REASON = AUDIT.REASON;
    private static final Field<LocalDateTime> CREATED = AUDIT.CREATED_AT;

    public Optional<User> lock(UUID id) {
        return dsl.selectFrom(APP_USER).where(APP_USER.ID.eq(id)).forUpdate().fetchOptionalInto(User.class);
    }
    public Optional<UserRestriction> find(UUID id) {
        return dsl.select(APP_USER.ID, APP_USER.ACCOUNT_STATUS, APP_USER.RESTRICTION_VERSION,
                         APP_USER.LAST_BAN_VERSION, APP_USER.RESTRICTION_SYNCED_VERSION)
                .from(APP_USER).where(APP_USER.ID.eq(id)).fetchOptional(r -> new UserRestriction(
                        r.get(APP_USER.ID), r.get(APP_USER.ACCOUNT_STATUS), r.get(APP_USER.RESTRICTION_VERSION),
                        r.get(APP_USER.LAST_BAN_VERSION), r.get(APP_USER.RESTRICTION_SYNCED_VERSION)));
    }
    public void change(UUID id, boolean banned, long version, long lastBanVersion) {
        dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, banned ? "BANNED" : "ACTIVE")
                .set(APP_USER.RESTRICTION_VERSION, version).set(APP_USER.LAST_BAN_VERSION, lastBanVersion)
                .where(APP_USER.ID.eq(id)).execute();
    }
    public void audit(UUID target, UUID actor, boolean banned, String reason) {
        // No FK to mutable accounts: the audit survives account deletion and stores no credentials.
        dsl.insertInto(AUDIT).columns(ID, TARGET, ACTOR, ACTION, REASON, CREATED)
                .values(UUID.randomUUID(), target, actor, banned ? "BAN" : "UNBAN", reason,
                        LocalDateTime.now(ZoneOffset.UTC)).execute();
    }
    public List<ModerationAudit> history(UUID id) {
        return dsl.select(ID, ACTION, REASON, ACTOR, CREATED).from(AUDIT).where(TARGET.eq(id))
                .orderBy(CREATED.desc(), ID.desc()).fetch(r -> new ModerationAudit(r.get(ID), r.get(ACTION),
                        r.get(REASON), r.get(ACTOR), r.get(CREATED)));
    }
    public List<UUID> pending() {
        return dsl.select(APP_USER.ID).from(APP_USER)
                .where(APP_USER.RESTRICTION_SYNCED_VERSION.lt(APP_USER.RESTRICTION_VERSION))
                .orderBy(APP_USER.ID).limit(25).fetch(APP_USER.ID);
    }
    public void acknowledge(UUID id, long version) {
        dsl.update(APP_USER).set(APP_USER.RESTRICTION_SYNCED_VERSION, version)
                .where(APP_USER.ID.eq(id)).and(APP_USER.RESTRICTION_VERSION.eq(version))
                .and(APP_USER.RESTRICTION_SYNCED_VERSION.lt(version)).execute();
    }
}
