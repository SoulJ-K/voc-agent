"""Versioned extra fictional source rows discovered by actual read-only investigation.

These are independently authored business records, not model answers or evaluation labels.
The first published replay is immutable; this supplement is included only in v002.
"""
from simulation_specs import r

SPEC_OVERRIDES = {"00001094": {"store": "서교점"}}
ROW_PATCHES = {
    "00001094": [("pickup_allocations", {"reserved_qty": 0, "allocated_before_cancel_qty": 1})],
    "00001108": [("quality_checks", {"barcode": "SIM-WOOL-1108", "inspection_item_ref": "VIRTUAL-ITEM-1108-1"})],
    "00001154": [("stock_balances", {"unit_ref": "VIRTUAL-UNIT-1154", "item": "베이지 조끼", "location": "MANNEQUIN"}), ("physical_checks", {"unit_ref": "VIRTUAL-UNIT-1154"})],
    "00001166": [("payment_events", {"refund_transaction_ref": "VIRTUAL-REFUND-1166"})],
}

EXTRA_ROWS = {
    "00001067": [
        r("catalog_snapshots", surface="CURRENT_HERO", image_text="탑 단품", option_scope="TOP_ONLY", captured_at="2026-12-07T18:20:00+09:00"),
        r("catalog_events", event="HERO_TEXT_CHANGE", changed_at="2026-12-06T14:00:00+09:00", previous_image_text="상하의 세트", new_image_text="탑 단품", previous_option_scope="TOP_ONLY", new_option_scope="TOP_ONLY", actor_ref="VIRTUAL-CATALOG-OPERATOR"),
    ],
    "00001069": [
        r("option_registry", active_options=["MEN_M","MEN_L","MEN_XL","WOMEN_S","WOMEN_M","WOMEN_L"], complete=True, registry_version="UNISEX-20261207-1"),
        r("customer_captures", capture_ref="VIRTUAL-CAPTURE-1", option="MEN_XL", displayed_table="WOMEN-SIZE-2", surface="MOBILE_APP", captured_at="2026-12-06T19:20:00+09:00"),
        r("customer_captures", capture_ref="VIRTUAL-CAPTURE-2", option="MEN_L", displayed_table="WOMEN-SIZE-2", surface="MOBILE_APP", captured_at="2026-12-06T19:25:00+09:00"),
    ],
    "00001083": [
        r("carrier_order_links", order_alias="PRIMARY", shipment_ref="COMBINED", tracking_number="VIRTUAL-TRACK-1083", saved=True),
        r("carrier_order_links", order_alias="SECOND", shipment_ref="COMBINED", tracking_number="VIRTUAL-TRACK-1083", saved=True),
        r("platform_shipment_links", order_alias="PRIMARY", tracking_number="VIRTUAL-TRACK-1083", link_state="SYNCED"),
        r("platform_shipment_links", order_alias="SECOND", tracking_number=None, link_state="PENDING_SYNC", inbound_event_tracking_number="VIRTUAL-TRACK-1083", queue_event_state="PENDING"),
    ],
    "00001094": [
        r("stock_balances", store="서교점", book_qty=1, physical_qty=1, reserved_qty=0, sellable_qty=1, counted_at="2026-12-07T18:20:00+09:00", stock_class="REGULAR"),
    ],
    "00001122": [
        r("component_deliveries", delivery_ref="VIRTUAL-DELIVERY-1122-1", component_lot="SNAP-LOT-1122", delivered_at="2026-11-15T09:00:00+09:00", received_qty=6000, supplier_ref="VIRTUAL-SNAP-SUPPLIER"),
        r("component_usages", production_date="2026-11-18", component_lot="SNAP-LOT-1122", delivery_ref="VIRTUAL-DELIVERY-1122-1"),
        r("component_usages", production_date="2026-11-21", component_lot="SNAP-LOT-1122", delivery_ref="VIRTUAL-DELIVERY-1122-1"),
    ],
    "00001126": [
        r("warehouse_dispatches", dispatch_ref="VIRTUAL-DISPATCH-1126-E", slot="BIN-17", destination_store="가상 동점", dispatched_qty=6, lot=None, label_version=None, distinction_mark_recorded=False),
        r("warehouse_dispatches", dispatch_ref="VIRTUAL-DISPATCH-1126-W", slot="BIN-17", destination_store="가상 서점", dispatched_qty=6, lot=None, label_version=None, distinction_mark_recorded=False),
    ],
    "00001153": [
        r("inbound_code_rules", shipment_code="FIT_SAMPLE", permitted_inbound_code="FITTING_SAMPLE_RECEIPT", saleable_flag=False),
        r("store_inbound_ledger", store="잠실점", inbound_ref="VIRTUAL-INBOUND-1153-J", source_shipment_ref="VIRTUAL-SAMPLE-1153-J", inbound_code="NORMAL_SALE_RECEIPT", received_qty=1, posted_saleable_flag=True, posted=True),
        r("store_inbound_ledger", store="성수점", inbound_ref="VIRTUAL-INBOUND-1153-S", source_shipment_ref="VIRTUAL-SAMPLE-1153-S", inbound_code="NORMAL_SALE_RECEIPT", received_qty=1, posted_saleable_flag=True, posted=True),
        r("sample_dispatches", shipment_ref="VIRTUAL-SAMPLE-1153-J", destination_store="잠실점", shipment_code="FIT_SAMPLE", qty=1, sale_stock_qty=0),
        r("sample_dispatches", shipment_ref="VIRTUAL-SAMPLE-1153-S", destination_store="성수점", shipment_code="FIT_SAMPLE", qty=1, sale_stock_qty=0),
    ],
    "00001154": [
        r("catalog_snapshots", surface="APP_STORE_INVENTORY", store="명동점", item="베이지 조끼", displayed_qty=1, unit_refs=["VIRTUAL-UNIT-1154"], inventory_version=7),
    ],
    "00001159": [
        r("notification_messages", message_ref="VIRTUAL-NOTICE-1159-OLD", kind="PICKUP_READY", sent_store="신촌점", displayed_order_suffix="1159", source_order_ref="REPLAY-00001159", delivery_state="DELIVERED", stale=True, text="주문 *1159 · 신촌점 준비 완료"),
        r("notification_messages", message_ref="VIRTUAL-NOTICE-1159-CURRENT", kind="PICKUP_READY", sent_store="홍대점", displayed_order_suffix="1159", source_order_ref="REPLAY-00001159", delivery_state="DELIVERED", stale=False, text="주문 *1159 · 홍대점 준비 완료"),
    ],
    "00001163": [
        r("fulfillment_dispatches", order_ref="MALL-1163", dispatch_ref="VIRTUAL-DISPATCH-1163-M", dispatch_at="2026-12-04T14:00:00+09:00", dispatched_qty=1, option="인디고", production_batch="DENIM-B3", warehouse="가상 동센터"),
        r("fulfillment_dispatches", order_ref="APP-1163", dispatch_ref="VIRTUAL-DISPATCH-1163-A", dispatch_at="2026-12-05T11:00:00+09:00", dispatched_qty=1, option="인디고", production_batch="DENIM-B3", warehouse="가상 동센터"),
        r("hq_intake_register", intake_ref="VIRTUAL-HQ-1163-M", received_at="2026-12-07T09:00:00+09:00", channel="OWN_MALL", order_ref="MALL-1163", photo_hash="PHOTO-HASH-1163-A", reported_surface="흰 가방 끈"),
        r("hq_intake_register", intake_ref="VIRTUAL-HQ-1163-A", received_at="2026-12-07T10:00:00+09:00", channel="PLATFORM_APP", order_ref="APP-1163", photo_hash="PHOTO-HASH-1163-B", reported_surface="아이보리 의자"),
        r("hq_intake_register", intake_ref="VIRTUAL-HQ-1163-S", received_at="2026-12-07T11:00:00+09:00", channel="연남점", order_ref=None, photo_hash="PHOTO-HASH-1163-A", reporter_identity_verified=False, link_state="UNLINKED"),
        r("intake_query_scope", item="세온 와이드 데님", option="인디고", period="2026-12-07", results=3, query_complete=True, unlinked_entries=1),
        r("physical_checks", check_type="UNLINKED_STORE_PHOTO_IDENTITY", state="NOT_CONFIRMED", assigned_role="QUALITY_MANAGER", intake_ref="VIRTUAL-HQ-1163-S"),
    ],
    "00001164": [
        r("pickup_expiry_rules", store="서교점", immediate_cancel_at_deadline=False, cancel_batch_time_local="09:00", next_cancel_evaluation_at="2026-12-08T09:00:00+09:00", exclude_approved_extension=True, pending_request_blocks_cancellation=False, approved_extension_deadline="2026-12-08T20:00:00+09:00"),
        r("store_hours", store="서교점", business_date="2026-12-08", opens_at="11:00", closes_at="20:00"),
    ],
    "00001166": [
        r("issuer_refund_postings", refund_transaction_ref="VIRTUAL-REFUND-1166", posting_ref="VIRTUAL-CREDIT-1166-1", amount=34000, state="POSTED", posted_at="2026-12-07T09:00:00+09:00"),
        r("issuer_refund_postings", refund_transaction_ref="VIRTUAL-REFUND-1166", posting_ref="VIRTUAL-CREDIT-1166-2", amount=8500, state="PENDING", expected_posting_date="2026-12-08"),
        r("issuer_statement", refund_transaction_ref="VIRTUAL-REFUND-1166", displayed_posted_refund=34000, pending_refund=8500, additional_fee=0, additional_coupon_deduction=0, as_of="2026-12-07T18:30:00+09:00"),
    ],
    "00001169": [
        r("store_exchange_intake", intake_ref="VIRTUAL-STORE-1169", received_period="2026-11-30/2026-12-06", order_ref=None, item_serial=None, serial_capture_state="NOT_CAPTURED", lookup_state="NO_ORDER_OR_SERIAL_REFERENCE"),
        r("fulfillment_dispatches", dispatch_ref="VIRTUAL-DISPATCH-1169-CUSTOMER", order_ref="REPLAY-00001169", production_batch="LOT-SHOE-7", warehouse="가상 남센터", scanned_basis="BOX_BARCODE", box_size="240"),
        r("store_supply_dispatches", dispatch_ref="VIRTUAL-DISPATCH-1169-STORE-SUPPLY", production_batch="LOT-SHOE-7", warehouse="가상 남센터", dispatch_period="2026-11-30/2026-12-06", incident_unit_link_verified=False),
        r("physical_checks", check_type="UNLINKED_STORE_ITEM_SERIAL", state="NOT_CONFIRMED", assigned_role="QUALITY_MANAGER", intake_ref="VIRTUAL-STORE-1169"),
    ],
}
for i, (option, day) in enumerate([("S","2026-11-18"),("S","2026-11-21"),("M","2026-11-18"),("M","2026-11-21")], 1):
    EXTRA_ROWS["00001122"].append(r("incident_order_lines", order_alias="RELATED_"+str(i), incident_ref="Q"+str(i), order_ref="VIRTUAL-QUALITY-ORDER-1122-"+str(i), item="카디건", option=option, qty=1, production_date=day, component_lot="SNAP-LOT-1122", delivery_ref="VIRTUAL-DELIVERY-1122-1"))
for option, waist in [("MEN_M",80),("MEN_L",84),("WOMEN_S",64),("WOMEN_M",68),("WOMEN_L",72)]:
    table="MEN-SIZE-4" if option.startswith("MEN_") else "WOMEN-SIZE-2"
    EXTRA_ROWS["00001069"].extend([
        r("product_specs", option=option, waist_cm=waist, approved_table=table),
        r("catalog_snapshots", surface="SELLER_PREVIEW", option=option, table=table),
        r("catalog_snapshots", surface="MOBILE_APP", option=option, table="WOMEN-SIZE-2", cached=option.startswith("MEN_")),
    ])
