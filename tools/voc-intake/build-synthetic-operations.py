#!/usr/bin/env python3
"""Publish an immutable, explicitly fictional replay database from authored source records."""
import argparse
import hashlib
import json
import pathlib
from collections import Counter
from simulation_specs import SPECS

ORIGIN = "NEWLY_GENERATED_SYNTHETIC_OPERATIONS"
CREATED = "2026-12-07"

def sha_bytes(data):
    return hashlib.sha256(data).hexdigest()

def encoded(obj):
    return (json.dumps(obj, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode()

def build(intakes, version="v001"):
    assert len(intakes) == 132 and {x["number"] for x in intakes} == set(SPECS), "all 132 cases need authored source records"
    records, bindings, shared = [], {}, {}
    def put(namespace, table, fields, clock, index):
        key = f"SIM-{version}-{namespace}-{table}-{index:02d}"
        row = {"id": key, "table": table, "source_system": "simulated."+table,
               "origin": ORIGIN, "version": version, "recorded_at": clock, "fields": fields}
        records.append(row)
        return key
    policies = [
        ("investigation_boundary", {"financial_execution_allowed": False, "customer_send_allowed": False,
          "investigation_completion_is_case_closure": False, "source_world": "NEW_FICTIONAL_REPLAY"}),
        ("financial_authority", {"cancel_order_role": "PAYMENT_AUTHORIZER", "cancel_authorization_role": "PAYMENT_AUTHORIZER",
          "refund_role": "PAYMENT_AUTHORIZER", "duplicate_capture_role": "PAYMENT_AUTHORIZER"}),
        ("quality_authority", {"pending_physical_or_lab_release_role": "QUALITY_MANAGER", "signed_final_overrides_unsigned_draft": True,
          "sample_result_applies_to_uninspected_lot": False}),
        ("store_authority", {"physical_stock_confirmation_role": "STORE_MANAGER", "pickup_extension_role": "STORE_MANAGER",
          "digital_inventory_view_reserves_stock": False}),
        ("security_authority", {"account_unlock_role": "SECURITY_AUTHORIZER", "seller_grant_change_role": "ACCOUNT_PERMISSION_OWNER",
          "customer_photo_share_role": "PRIVACY_AUTHORIZER", "do_not_request_secret_values_in_voc": True}),
        ("exception_authority", {"conflicting_official_notice_role": "CUSTOMER_POLICY_MANAGER", "policy_exception_auto_approval": False}),
        ("carrier_authority", {"unconfirmed_physical_parcel_location_role": "CARRIER_SUPERVISOR"}),
    ]
    policy_ids = [put("GLOBAL", "policies", {"policy_code": key, **fields}, "2026-12-07T00:00:00+09:00", i+1) for i, (key, fields) in enumerate(policies)]
    for intake in intakes:
        number = intake["number"]
        spec = dict(SPECS[number])
        if version == "v002":
            from simulation_source_updates import SPEC_OVERRIDES
            spec.update(SPEC_OVERRIDES.get(number, {}))
        namespace = spec.get("shared_world", number)
        clock = spec.get("clock", "2026-12-07T18:30:00+09:00")
        if namespace in shared:
            ids = shared[namespace]
        else:
            ids, counts = [], Counter()
            rows = [(table, dict(fields)) for table, fields in spec["rows"]]
            if version == "v002":
                from simulation_source_updates import EXTRA_ROWS, ROW_PATCHES
                rows += [(table, dict(fields)) for table, fields in EXTRA_ROWS.get(number, [])]
                for table, patch in ROW_PATCHES.get(number, []):
                    for row_table, fields in rows:
                        if row_table == table:
                            fields.update(patch)
            amount, discount, points = spec["amount"], spec.get("discount", 0), spec.get("points", 0)
            order_rows = []
            if spec["order"]:
                aliases = ["PRIMARY"] + sorted({f.get("order_alias") for t, f in rows if t == "order_events" and f.get("order_alias") not in (None, "PRIMARY")})
                for alias in aliases:
                    event = next((f for t, f in reversed(rows) if t == "order_events" and f.get("order_alias", "PRIMARY") == alias), {})
                    payable = amount-discount-points if alias == "PRIMARY" else event.get("payable_amount", amount)
                    state = event.get("state", "CANCELLED" if event.get("cancelled_at") else "CONFIRMED")
                    ref = spec.get("order_ref", "REPLAY-"+namespace) + ("-2" if alias != "PRIMARY" else "")
                    order_rows.append(("orders", {"order_alias": alias, "order_ref": ref, "customer_ref": "VIRTUAL-CUSTOMER-"+namespace,
                        "state": state, "currency": "KRW", "goods_amount": amount if alias == "PRIMARY" else payable,
                        "discount_amount": discount if alias == "PRIMARY" else 0, "points_spent": points if alias == "PRIMARY" else 0,
                        "payable_amount": payable, "item": spec["item"], "store": spec["store"]}))
                if not any(t == "order_lines" for t, f in rows):
                    rows.append(("order_lines", {"order_alias": "PRIMARY", "line_ref": "L1", "item": spec["item"], "qty": 1,
                        "goods_amount": amount, "allocated_coupon_discount": discount, "points_allocated": points, "net_item_amount": amount-discount-points}))
                if not any(t == "payment_events" for t, f in rows):
                    for _, order in order_rows:
                        rows.append(("payment_events", {"order_alias": order["order_alias"], "authorization": "AUTHORIZED",
                            "capture_amount": order["payable_amount"], "refund_amount": order["payable_amount"] if order["state"] == "CANCELLED" else 0,
                            "refund_state": "SETTLED" if order["state"] == "CANCELLED" else "NONE"}))
            rows = order_rows + rows
            order_ids = {}
            for table, fields in rows:
                counts[table] += 1
                if table == "orders":
                    order_ids[fields["order_alias"]] = f"SIM-{version}-{namespace}-{table}-{counts[table]:02d}"
            counts.clear()
            for table, fields in rows:
                counts[table] += 1
                alias = fields.get("order_alias", "PRIMARY")
                if table != "orders" and alias in order_ids:
                    fields["order_id"] = order_ids[alias]
                if table == "payment_events":
                    fields.setdefault("capture_amount", 0)
                    fields.setdefault("refund_amount", 0)
                    fields.setdefault("currency", "KRW")
                    fields.setdefault("authorization", "VOIDED" if fields.get("event_type") == "AUTH_VOID" else "AUTHORIZED" if fields["capture_amount"] else "NOT_CAPTURED")
                    fields.setdefault("transaction_ref", f"TX-{namespace}-{counts[table]}")
                ids.append(put(namespace, table, fields, clock, counts[table]))
            shared[namespace] = ids
        bindings[intake["case_identity"]] = {"case_number": number, "salesforce_id": intake["salesforce_id"],
            "body_sha256": intake["body_sha256"], "subject_sha256": sha_bytes(intake["subject"].encode()),
            "scenario_id": "REPLAY-"+namespace, "scenario_business_date": "2026-12-07", "scenario_clock": clock,
            "record_ids": ids + policy_ids}
    validate(records, bindings)
    return {"records": records}, {"bindings": bindings}

def validate(records, bindings):
    by_id = {r["id"]: r for r in records}
    assert len(by_id) == len(records), "duplicate source identity"
    order_keys = set()
    for row in records:
        f = row["fields"]
        assert row["origin"] == ORIGIN and row["id"].startswith("SIM-"), "source provenance missing"
        assert not any(x in json.dumps(row) for x in ["expected_outcome", "expected_response", "Expected_SOP__c", "Resolved_SOP__c"]), "evaluation labels forbidden"
        if row["table"] == "orders":
            assert f["order_ref"] not in order_keys, "one external order key must have one source row"
            order_keys.add(f["order_ref"])
            assert f["goods_amount"]-f["discount_amount"]-f["points_spent"] == f["payable_amount"] >= 0, "order arithmetic"
        if f.get("order_id"):
            assert by_id[f["order_id"]]["table"] == "orders", "broken order foreign key"
        if row["table"] == "payment_events":
            assert f["capture_amount"] >= 0 and f["refund_amount"] >= 0, "negative posted monetary amount"
        if row["table"] == "stock_balances":
            assert all(v >= 0 for k, v in f.items() if k.endswith("_qty") and isinstance(v, int)), "negative inventory"
    assert len(bindings) == 132
    assert all(len(b["record_ids"]) >= 8 and all(x in by_id for x in b["record_ids"]) for b in bindings.values())
    for b in bindings.values():
        namespace = b["scenario_id"].removeprefix("REPLAY-")
        for key in b["record_ids"]:
            row = by_id[key]
            assert key.startswith(f"SIM-{row['version']}-{namespace}-") or row["table"] == "policies" and "-GLOBAL-" in key, "foreign case source leakage"
            if row["fields"].get("order_id"):
                assert row["fields"]["order_id"] in b["record_ids"], "order reference outside this case scope"

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--intakes", type=pathlib.Path, required=True)
    parser.add_argument("--output", type=pathlib.Path, required=True)
    parser.add_argument("--version", default="v001")
    args = parser.parse_args()
    assert args.version in ("v001", "v002"), "known immutable dataset version required"
    assert not args.output.exists(), "publish to a new version directory; never overwrite"
    intakes = json.loads(args.intakes.read_text())
    records, bindings = build(intakes, args.version)
    args.output.mkdir(parents=True)
    files = {}
    for name, value in [("records.json", records), ("bindings.json", bindings)]:
        data = encoded(value)
        (args.output/name).write_bytes(data)
        files[name] = sha_bytes(data)
    manifest = {"schema_version": 1, "synthetic": True, "origin": ORIGIN, "version": args.version,
        "created_date": CREATED, "case_count": 132, "record_count": len(records["records"]), "files": files,
        "authoring_sha256": sha_bytes(pathlib.Path(__file__).with_name("simulation_specs.py").read_bytes()),
        "meaning": "2026-12-07 새로 제작한 가상 재현 데이터입니다. 과거 Salesforce 거래의 실증 자료가 아니며 기존 VOC와 이력을 변경하지 않습니다."}
    if args.version == "v002":
        manifest["supplement_sha256"] = sha_bytes(pathlib.Path(__file__).with_name("simulation_source_updates.py").read_bytes())
    (args.output/"manifest.json").write_bytes(encoded(manifest))
    print(json.dumps({"cases": 132, "records": len(records["records"]), "tables": dict(Counter(x["table"] for x in records["records"])), "version": args.version}, ensure_ascii=False))

if __name__ == "__main__":
    main()
