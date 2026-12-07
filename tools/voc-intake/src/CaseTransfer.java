import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;

/** The caller verifies staff permissions and holds the case lock through mutation and save. */
final class CaseTransfer {
    private static final String CURRENT = "collaboration_transfer";
    private static final String HISTORY = "collaboration_transfer_history";

    static JsonObject request(JsonObject row, String actorAccount, String actorTeam,
            String recipientAccount, String recipientTeam, JsonObject payload) {
        return request(row, actorAccount, actorTeam, recipientAccount, recipientTeam, payload, Instant.now());
    }

    static JsonObject request(JsonObject row, String actorAccount, String actorTeam,
            String recipientAccount, String recipientTeam, JsonObject payload, Instant now) {
        return request(row,actorAccount,actorTeam,recipientAccount,recipientTeam,payload,now,false);
    }

    /** The caller has already checked current global-manager authority and locks the case. Recipient acceptance stays required. */
    static JsonObject requestManaged(JsonObject row,String manager,String managerTeam,String recipient,String team,JsonObject payload) {
        var result=request(row,manager,VocIntake.string(row,"owner"),recipient,team,payload,Instant.now(),true);
        result.addProperty("requested_by_team",managerTeam);
        row.add(CURRENT,result.deepCopy());return result;
    }

    private static JsonObject request(JsonObject row,String actorAccount,String actorTeam,String recipientAccount,
                                      String recipientTeam,JsonObject payload,Instant now,boolean managed) {
        VocIntake.fields(payload, "case_identity", "id", "to_account", "due_at");
        String caseId = caseIdentity(row, payload);
        String id = VocIntake.string(payload, "id");
        VocIntake.require(actorAccount != null && !actorAccount.isBlank() && actorTeam != null && !actorTeam.isBlank()
            && VocIntake.string(payload, "to_account").equals(recipientAccount)
            && recipientTeam != null && !recipientTeam.isBlank() && !actorAccount.equals(recipientAccount),
            "이관 요청자 또는 수신자 불일치");
        Instant due = deadline(payload);

        JsonObject active = current(row, now);
        JsonObject existing = find(row, active, id);
        if (existing != null) {
            VocIntake.require(actorAccount.equals(VocIntake.string(existing, "from_account"))
                && actorTeam.equals(VocIntake.string(existing, "from_team"))
                && recipientAccount.equals(VocIntake.string(existing, "to_account"))
                && recipientTeam.equals(VocIntake.string(existing, "to_team")) && due.equals(deadline(existing)),
                "기존 이관 요청 ID와 내용 불일치");
            return existing.deepCopy();
        }

        String ownerAccount = ownerAccount(row, "owner_account");
        VocIntake.require(actorTeam.equals(VocIntake.string(row, "owner"))
            && (managed || ownerAccount == null || actorAccount.equals(ownerAccount)), "현재 문의 담당권 필요");
        VocIntake.require(due.isAfter(now), "미래 이관 기한 필요");
        VocIntake.require(active == null || !"PENDING".equals(VocIntake.string(active, "status")),
            "이 문의에 응답 대기 중인 이관 요청이 있습니다");

        JsonObject transfer = new JsonObject();
        transfer.addProperty("case_identity", caseId);
        transfer.addProperty("id", id);
        transfer.addProperty("from_account", actorAccount);
        transfer.addProperty("from_team", actorTeam);
        if (ownerAccount != null) transfer.addProperty("from_owner_account", ownerAccount);
        transfer.addProperty("to_account", recipientAccount);
        transfer.addProperty("to_team", recipientTeam);
        transfer.addProperty("requested_at", now.toString());
        transfer.addProperty("due_at", due.toString());
        transfer.addProperty("status", "PENDING");

        if (active != null && "OVERDUE".equals(VocIntake.string(active, "status"))) appendHistory(row, active);
        row.add(CURRENT, transfer);
        return transfer.deepCopy();
    }

    static JsonObject decide(JsonObject row, String actorAccount, JsonObject payload) {
        return decide(row, actorAccount, payload, Instant.now());
    }

    static JsonObject decide(JsonObject row, String actorAccount, JsonObject payload, Instant now) {
        VocIntake.fields(payload, "case_identity", "id", "decision");
        caseIdentity(row, payload);
        String id = VocIntake.string(payload, "id");
        String outcome = switch (VocIntake.string(payload, "decision")) {
            case "ACCEPT" -> "ACCEPTED";
            case "DECLINE" -> "DECLINED";
            default -> throw new IllegalArgumentException("수락 또는 거절 응답 필요");
        };

        JsonObject active = current(row, now);
        JsonObject transfer = find(row, active, id);
        VocIntake.require(transfer != null && VocIntake.string(transfer, "to_account").equals(actorAccount),
            "일치하는 이관 요청 및 지정 수신자 필요");
        String status = VocIntake.string(transfer, "status");
        if (outcome.equals(status)) return transfer.deepCopy();
        VocIntake.require(transfer == active && "PENDING".equals(status), "기한 내 응답 대기 중인 이관 요청 필요");
        VocIntake.require(VocIntake.string(row, "owner").equals(VocIntake.string(transfer, "from_team"))
            && Objects.equals(ownerAccount(row, "owner_account"), ownerAccount(transfer, "from_owner_account")),
            "이관 요청 이후 문의 담당이 바뀌었습니다");

        String recipientTeam = VocIntake.string(transfer, "to_team");
        transfer.addProperty("status", outcome);
        transfer.addProperty("decided_at", now.toString());
        transfer.addProperty("decided_by", actorAccount);
        appendHistory(row, transfer);
        if ("ACCEPTED".equals(outcome)) {
            row.addProperty("owner", recipientTeam);
            row.addProperty("owner_account", actorAccount);
        }
        row.add(CURRENT, transfer);
        return transfer.deepCopy();
    }

    static JsonObject current(JsonObject row) {
        return current(row, Instant.now());
    }

    static JsonObject current(JsonObject row, Instant now) {
        var saved = row.get(CURRENT);
        if (saved == null || saved.isJsonNull()) return null;
        JsonObject projected = VocIntake.object(saved).deepCopy();
        if ("PENDING".equals(VocIntake.string(projected, "status")) && !now.isBefore(deadline(projected))) {
            projected.addProperty("status", "OVERDUE");
        }
        return projected;
    }

    private static String caseIdentity(JsonObject row, JsonObject payload) {
        String id = VocIntake.string(row, "id");
        VocIntake.require(id.equals(VocIntake.string(payload, "case_identity")), "이관 대상 문의 불일치");
        return id;
    }

    private static String ownerAccount(JsonObject object, String field) {
        var account = object.get(field);
        return account == null || account.isJsonNull() ? null : VocIntake.text(account);
    }

    private static Instant deadline(JsonObject object) {
        try { return Instant.parse(VocIntake.string(object, "due_at")); }
        catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("이관 기한은 날짜와 시간대가 포함된 시각이어야 합니다", invalid);
        }
    }

    private static JsonObject find(JsonObject row, JsonObject active, String id) {
        if (active != null && id.equals(VocIntake.string(active, "id"))) return active;
        var history = row.getAsJsonArray(HISTORY);
        if (history != null) {
            for (var entry : history) {
                JsonObject previous = VocIntake.object(entry);
                if (id.equals(VocIntake.string(previous, "id"))) return previous;
            }
        }
        return null;
    }

    private static void appendHistory(JsonObject row, JsonObject transfer) {
        JsonArray history = row.getAsJsonArray(HISTORY);
        if (history == null) {
            history = new JsonArray();
            row.add(HISTORY, history);
        }
        history.add(transfer.deepCopy());
    }
}
