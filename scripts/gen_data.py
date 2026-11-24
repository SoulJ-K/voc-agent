#!/usr/bin/env python3
"""장애·VOC 대응 Agent 가상 데이터 생성 스크립트.

실행:  python3 scripts/gen_data.py
결과:  data/sop.csv, data/past_cases.csv, data/incident_logs.csv, data/test_cases.csv

- 모든 데이터는 가상 쇼핑몰의 것이다. 실제 회사·고객·주문 정보가 아니다.
- 난수를 쓰지 않고 데이터를 아래에 그대로 적어 두어, 몇 번을 실행해도 같은 파일이 나온다.
- 시각은 한국 시간(KST)으로 적고, CSV에는 UTC ISO 8601(끝에 Z)로 바꿔 넣는다.
- 주문번호 형식: YYYYMMDD-NNNNN (주문일 8자리 + 일련번호 5자리, 14자). Login 건은 주문번호가 없다.
- 선택 목록 값은 org의 철자 그대로 쓴다: Payment/Order/Shipping/Login/Coupon, ERROR/WARN,
  Closed/New, Phone/Email/Web, High/Medium/Low.

넣는 순서(PRD 8번): sop.csv → past_cases.csv → incident_logs.csv.
test_cases.csv는 2주 차에 Trigger를 만든 뒤에 넣는다.
"""
import csv
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "data"

KST = timezone(timedelta(hours=9))


def utc(kst_text: str) -> str:
    """'2026-10-02 14:12:33' (KST) → '2026-10-02T05:12:33.000Z' (UTC)."""
    dt = datetime.strptime(kst_text, "%Y-%m-%d %H:%M:%S").replace(tzinfo=KST)
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000Z")


# ---------------------------------------------------------------------------
# 1. SOP 10건: (오류 코드, 분류, SOP 이름, 조치 단계)
# ---------------------------------------------------------------------------
SOPS = [
    ("PAY-503", "Payment", "결제 서버 응답 없음 대응",
     "1. PG사 상태 페이지와 모니터링에서 응답 지연·장애 여부를 확인한다.\n"
     "2. 승인 대기(PENDING) 상태로 남은 결제 건을 조회해 취소 처리한다.\n"
     "3. 고객에게 결제가 완료되지 않았음을 안내하고 재결제를 요청한다.\n"
     "4. PG 장애가 10분 이상 이어지면 공지를 올리고 담당자에게 알린다."),
    ("PAY-401", "Payment", "카드 인증 실패 대응",
     "1. PG 응답의 카드사 오류 코드와 사유(한도 초과, 비밀번호 오류 등)를 확인한다.\n"
     "2. 카드사 사유를 고객에게 안내하고 다른 카드나 결제수단을 권한다.\n"
     "3. 같은 카드사에서 반복되면 PG사에 문의한다."),
    ("ORD-409", "Order", "재고 부족 주문 실패 대응",
     "1. 상품 재고 수량과 창고 시스템의 실제 재고를 비교한다.\n"
     "2. 수량이 다르면 재고 동기화 배치를 다시 실행한다.\n"
     "3. 이미 결제된 주문은 취소와 환불을 진행하고 고객에게 안내한다."),
    ("ORD-500", "Order", "주문 저장 오류 대응",
     "1. WAS 로그에서 주문 저장 시점의 예외와 트랜잭션 롤백 여부를 확인한다.\n"
     "2. 같은 주문번호나 같은 장바구니로 중복 주문이 생겼는지 확인한다.\n"
     "3. 중복이 있으면 하나만 남기고, 없으면 고객에게 재주문을 안내한다."),
    ("SHP-404", "Shipping", "송장번호 조회 불가 대응",
     "1. 택배사 시스템에 송장이 등록됐는지 확인한다.\n"
     "2. 미등록이면 물류팀에 송장 재전송을 요청한다.\n"
     "3. 등록 후 고객에게 송장번호와 조회 방법을 안내한다."),
    ("SHP-408", "Shipping", "배송 상태 갱신 지연 대응",
     "1. 택배사 연동 배치의 마지막 실행 시각과 상태를 확인한다.\n"
     "2. 실패했거나 지연되면 배치를 수동으로 다시 실행한다.\n"
     "3. 갱신 후 고객에게 현재 배송 상태를 안내한다."),
    ("LGN-401", "Login", "계정 잠김 대응",
     "1. 비밀번호 5회 오류로 잠긴 계정인지 확인한다.\n"
     "2. 본인 확인(이름, 휴대폰 번호) 후 잠금을 해제한다.\n"
     "3. 비밀번호 재설정을 안내한다."),
    ("LGN-503", "Login", "소셜 로그인 장애 대응",
     "1. 외부 인증 서버(소셜 로그인 제공사)의 상태를 확인한다.\n"
     "2. 장애 중이면 이메일 로그인을 임시로 안내한다.\n"
     "3. 복구되면 공지를 올리고 로그인 실패율이 정상으로 돌아왔는지 확인한다."),
    ("CPN-400", "Coupon", "쿠폰 조건 불충족 대응",
     "1. 쿠폰의 최소 주문 금액, 대상 상품·카테고리, 중복 사용 조건을 확인한다.\n"
     "2. 고객 주문이 어느 조건에 걸렸는지 찾아 안내한다.\n"
     "3. 조건 안내가 잘못됐다면 쿠폰 설명 수정을 요청한다."),
    ("CPN-410", "Coupon", "만료 쿠폰 사용 대응",
     "1. 쿠폰의 만료일과 고객이 사용하려 한 시각을 확인한다.\n"
     "2. 만료 당일 자정 전후 같은 경계 사례는 정책에 따라 재발급한다.\n"
     "3. 그 외에는 만료 안내와 함께 사용 가능한 다른 쿠폰을 안내한다."),
]
SOP_CODES = {s[0] for s in SOPS}

# ---------------------------------------------------------------------------
# 2. 해결된 과거 Case 30건 (Status=Closed, Resolved_SOP 채움). Case마다 로그 1줄.
#    (번호, 발생 시각 KST, 주문번호, Origin, Priority, Category, Case의 오류 코드,
#     해결한 SOP 코드, 제목, 내용, 로그 레벨, 로그 오류 코드, 로그 메시지)
#    헷갈리는 사례: ① P28 코드 없음 ② P03 코드 없음 ③ P16 소문자 ④ P07 분류 틀림
#                   ⑤ P20 원인 같음(SHP-404→SHP-408) ⑥ P05 원인 같음(ORD-500→PAY-503)
# ---------------------------------------------------------------------------
PAST = [
    # --- PAY-503으로 해결 (5건) ---
    ("P01", "2026-10-02 14:12:33", "20261002-00417", "Web", "High", "Payment", "PAY-503", "PAY-503",
     "결제 버튼을 눌렀는데 계속 로딩만 돼요",
     "카드 결제를 눌렀는데 한참 로딩만 되다가 결제 서버 응답 없음(PAY-503)이라고 떴어요. 결제 완료 문자는 안 왔는데 결제가 된 건지 확인 부탁드려요.",
     "ERROR", "PAY-503",
     "[PaymentService] PG approval request timed out after 30000ms orderNo=20261002-00417 pg=PG-A status=PENDING"),
    ("P02", "2026-10-08 21:40:05", "20261008-01122", "Phone", "High", "Payment", "PAY-503", "PAY-503",
     "결제 오류 PAY-503이 떴어요",
     "결제하는데 PAY-503 결제 서버 응답 없음이라고 떠서 두 번 시도했어요. 둘 다 안 됐는데 카드사 앱에는 승인 내역이 떠요. 취소해 주세요.",
     "ERROR", "PAY-503",
     "[PaymentService] PG approval response missing orderNo=20261008-01122 pg=PG-A retry=2 status=PENDING"),
    ("P03", "2026-10-15 12:05:48", "20261015-00088", "Email", "Medium", "Payment", "", "PAY-503",  # ② 코드 없음
     "결제했는데 주문이 안 보여요",
     "점심시간에 결제를 했는데 주문 내역에 아무것도 없어요. 카드사에서는 승인됐다고 문자가 왔고요. 주문번호는 20261015-00088 이에요.",
     "ERROR", "PAY-503",
     "[PaymentService] PG approval callback not received within 30000ms orderNo=20261015-00088 status=PAYMENT_PENDING"),
    ("P04", "2026-10-22 03:14:20", "20261022-00009", "Web", "High", "Payment", "PAY-503", "PAY-503",
     "새벽에 결제가 안 돼요",
     "새벽 3시쯤 타임세일 결제하는데 결제 서버 응답 없음(PAY-503)이라고 나와요. 다른 카드로 해도 똑같아요.",
     "ERROR", "PAY-503",
     "[PaymentService] PG gateway unreachable (connect timeout 10000ms) orderNo=20261022-00009 pg=PG-A"),
    ("P05", "2026-10-27 16:48:11", "20261027-00731", "Phone", "Medium", "Order", "ORD-500", "PAY-503",  # ⑥ 원인 같음
     "주문 오류가 났는데 돈은 빠져나갔어요",
     "주문 마지막 단계에서 주문 저장 중 오류(ORD-500)라고 떴는데 카드 승인 문자는 왔어요. 주문 내역에는 아무것도 없어요.",
     "ERROR", "ORD-500",
     "[OrderService] order save failed orderNo=20261027-00731 cause=payment approval response timeout (PG latency 31200ms) rollback=true"),
    # --- PAY-401로 해결 (3건) ---
    ("P06", "2026-10-05 10:22:37", "20261005-00256", "Web", "Medium", "Payment", "PAY-401", "PAY-401",
     "카드 인증이 자꾸 실패해요",
     "카드 비밀번호 앞 두 자리를 넣고 인증하면 카드 인증 실패(PAY-401)라고 나와요. 카드는 정상인데요.",
     "ERROR", "PAY-401",
     "[PaymentService] card authentication failed orderNo=20261005-00256 issuerCode=51 reason=INSUFFICIENT_LIMIT"),
    ("P07", "2026-10-13 19:30:52", "20261013-00904", "Phone", "Medium", "Order", "PAY-401", "PAY-401",  # ④ 분류 틀림
     "주문이 안 돼요",
     "주문하려고 하는데 마지막에 자꾸 안 된다고 해요. 뭐가 문제인지 모르겠어요. 화면에 PAY-401이라고 적혀 있었어요.",
     "ERROR", "PAY-401",
     "[PaymentService] card authentication failed orderNo=20261013-00904 issuerCode=05 reason=DO_NOT_HONOR"),
    ("P08", "2026-10-24 11:05:09", "20261024-00333", "Email", "Low", "Payment", "PAY-401", "PAY-401",
     "해외 카드로 결제가 안 돼요",
     "해외에서 발급받은 카드로 결제하니 카드 인증 실패(PAY-401)가 떠요. 국내 카드는 돼요.",
     "ERROR", "PAY-401",
     "[PaymentService] card authentication failed orderNo=20261024-00333 issuerCode=62 reason=RESTRICTED_CARD"),
    # --- ORD-409로 해결 (4건) ---
    ("P09", "2026-10-01 09:03:15", "20261001-00012", "Web", "Medium", "Order", "ORD-409", "ORD-409",
     "재고가 있다고 나오는데 주문이 안 돼요",
     "상품 페이지에는 재고 있음인데 주문하면 재고 부족(ORD-409)이라고 실패해요.",
     "ERROR", "ORD-409",
     "[OrderService] insufficient stock sku=SKU-10483 requested=1 available=0 orderNo=20261001-00012"),
    ("P10", "2026-10-09 20:15:44", "20261009-00640", "Phone", "Medium", "Order", "ORD-409", "ORD-409",
     "결제까지 했는데 주문이 취소됐어요",
     "결제를 다 했는데 재고 부족(ORD-409)으로 주문이 실패했다고 문자가 왔어요. 환불은 언제 되나요?",
     "ERROR", "ORD-409",
     "[OrderService] insufficient stock after payment sku=SKU-20917 requested=2 available=1 orderNo=20261009-00640 action=AUTO_CANCEL"),
    ("P11", "2026-10-17 15:47:30", "20261017-00521", "Web", "Low", "Order", "ORD-409", "ORD-409",
     "품절 상품이 장바구니에서 주문돼요",
     "장바구니에 담아둔 상품이 품절인데도 주문이 들어가다가 ORD-409 오류가 나요.",
     "ERROR", "ORD-409",
     "[OrderService] insufficient stock sku=SKU-33021 requested=1 available=0 orderNo=20261017-00521 cartSync=STALE"),
    ("P12", "2026-10-30 13:28:02", "20261030-00277", "Email", "Medium", "Order", "ORD-409", "ORD-409",
     "주문 실패 ORD-409",
     "ORD-409 오류로 주문이 안 돼요. 수량 1개인데도 그래요.",
     "ERROR", "ORD-409",
     "[OrderService] insufficient stock sku=SKU-10483 requested=1 available=0 orderNo=20261030-00277 warehouseQty=12 mismatch=true"),
    # --- ORD-500으로 해결 (2건) ---
    ("P13", "2026-10-06 18:52:19", "20261006-00811", "Web", "High", "Order", "ORD-500", "ORD-500",
     "주문이 두 번 들어갔어요",
     "주문하다가 ORD-500 오류가 나서 다시 했는데 주문 내역에 두 건이 있어요. 하나 취소해 주세요.",
     "ERROR", "ORD-500",
     "[OrderService] order save failed orderNo=20261006-00811 cause=DuplicateKeyException ORDER_ITEM_PK clientRetry=true"),
    ("P14", "2026-10-20 10:40:57", "20261020-00105", "Phone", "Medium", "Order", "ORD-500", "ORD-500",
     "주문 저장 오류가 떠요",
     "주문 완료 버튼을 누르면 주문 저장 중 오류가 발생했습니다(ORD-500)라고 나와요.",
     "ERROR", "ORD-500",
     "[OrderService] order save failed orderNo=20261020-00105 cause=NullPointerException at OrderMapper.insertItems rollback=true"),
    # --- SHP-404로 해결 (4건) ---
    ("P15", "2026-10-03 11:11:26", "20261003-00017", "Web", "Low", "Shipping", "SHP-404", "SHP-404",
     "송장번호가 없다고 나와요",
     "배송 시작 문자는 왔는데 배송 조회를 누르면 송장번호를 찾을 수 없음(SHP-404)이라고 나와요.",
     "ERROR", "SHP-404",
     "[ShippingService] tracking number not found orderNo=20261003-00017 carrier=CARRIER-A invoiceNo=null"),
    ("P16", "2026-10-11 14:33:41", "20261011-00462", "Email", "Low", "Shipping", "shp-404", "SHP-404",  # ③ 소문자
     "배송조회 오류 shp-404",
     "배송 조회하면 shp-404 라고만 떠요. 언제 받을 수 있나요?",
     "ERROR", "SHP-404",
     "[ShippingService] tracking number not found orderNo=20261011-00462 carrier=CARRIER-B invoiceNo=null"),
    ("P17", "2026-10-19 09:50:08", "20261019-00230", "Phone", "Medium", "Shipping", "SHP-404", "SHP-404",
     "택배 조회가 안 돼요",
     "택배사 홈페이지에서 송장번호를 넣어도 없는 번호라고 해요. 앱에서는 SHP-404라고 떠요.",
     "ERROR", "SHP-404",
     "[ShippingService] tracking number not found orderNo=20261019-00230 carrier=CARRIER-A invoiceNo=603211004518 registered=false"),
    ("P18", "2026-10-28 17:05:33", "20261028-00590", "Web", "Low", "Shipping", "SHP-404", "SHP-404",
     "배송 정보가 안 떠요",
     "주문 상세에서 배송 정보가 비어 있어요. 오류 코드 SHP-404.",
     "ERROR", "SHP-404",
     "[ShippingService] tracking number not found orderNo=20261028-00590 carrier=CARRIER-C invoiceNo=null"),
    # --- SHP-408로 해결 (3건) ---
    ("P19", "2026-10-07 08:45:12", "20261007-00142", "Web", "Low", "Shipping", "SHP-408", "SHP-408",
     "배송 상태가 며칠째 그대로예요",
     "배송중이라고만 3일째 떠 있어요(SHP-408). 택배사에서는 이미 배달 완료라는데요.",
     "WARN", "SHP-408",
     "[CarrierSyncBatch] tracking status not updated for 72h orderNo=20261007-00142 carrier=CARRIER-A lastSync=2026-10-04T02:00:00Z"),
    ("P20", "2026-10-16 13:20:46", "20261016-00377", "Phone", "Medium", "Shipping", "SHP-404", "SHP-408",  # ⑤ 원인 같음
     "송장번호 조회가 안 돼요",
     "배송 조회를 누르면 송장번호를 찾을 수 없음(SHP-404)이라고 나와요. 어제 출고됐다고 문자는 왔어요.",
     "ERROR", "SHP-404",
     "[ShippingService] tracking number not found orderNo=20261016-00377 carrier=CARRIER-B invoiceNo=null note=carrier batch CARRIER-B delayed 45 min, invoice feed pending"),
    ("P21", "2026-10-25 10:10:29", "20261025-00066", "Email", "Low", "Shipping", "SHP-408", "SHP-408",
     "배송 상태 갱신이 안 돼요",
     "배송 완료됐는데 앱에서는 아직 배송중으로 나와요(SHP-408).",
     "ERROR", "SHP-408",
     "[CarrierSyncBatch] carrier status sync failed orderNo=20261025-00066 carrier=CARRIER-C httpStatus=504 job=CARRIER_SYNC_0600"),
    # --- LGN-401로 해결 (3건, 주문번호 없음) ---
    ("P22", "2026-10-02 09:30:55", "", "Phone", "Medium", "Login", "LGN-401", "LGN-401",
     "계정이 잠겼다고 나와요",
     "비밀번호를 몇 번 틀렸더니 계정 잠김(LGN-401)이라고 나와요. 풀어 주세요.",
     "WARN", "LGN-401",
     "[AuthService] account locked after 5 failed attempts memberId=M100482 ip=203.0.113.24"),
    ("P23", "2026-10-14 20:02:17", "", "Web", "Medium", "Login", "LGN-401", "LGN-401",
     "로그인하면 LGN-401 오류",
     "로그인하면 LGN-401 계정 잠김이라고 떠요. 비밀번호를 바꾼 적도 없는데요.",
     "WARN", "LGN-401",
     "[AuthService] account locked after 5 failed attempts memberId=M203311 ip=198.51.100.7"),
    ("P24", "2026-10-26 12:40:03", "", "Email", "Low", "Login", "LGN-401", "LGN-401",
     "아이디가 잠겼어요",
     "아이디 잠김(LGN-401) 상태인데 어떻게 풀어야 하나요?",
     "WARN", "LGN-401",
     "[AuthService] account locked after 5 failed attempts memberId=M308820 ip=203.0.113.91"),
    # --- LGN-503으로 해결 (2건, 주문번호 없음) ---
    ("P25", "2026-10-12 19:15:38", "", "Web", "High", "Login", "LGN-503", "LGN-503",
     "소셜 로그인이 안 돼요",
     "간편 로그인을 누르면 LGN-503 오류가 나고 처음 화면으로 돌아가요.",
     "ERROR", "LGN-503",
     "[AuthService] social login provider unavailable provider=SOCIAL-A httpStatus=503 memberId=M150977"),
    ("P26", "2026-10-23 22:30:49", "", "Phone", "High", "Login", "LGN-503", "LGN-503",
     "로그인이 전부 안 돼요",
     "밤 10시 넘어서부터 간편 로그인이 계속 실패해요(LGN-503). 친구들도 똑같대요.",
     "ERROR", "LGN-503",
     "[AuthService] social login provider timeout provider=SOCIAL-B elapsed=15000ms memberId=M277104 failRate5m=38%"),
    # --- CPN-400으로 해결 (1건) ---
    ("P27", "2026-10-18 16:10:24", "20261018-00448", "Web", "Low", "Coupon", "CPN-400", "CPN-400",
     "쿠폰이 안 먹혀요",
     "10% 쿠폰을 넣었는데 사용할 수 없다고 나와요(CPN-400). 3만원 가까이 샀는데요.",
     "WARN", "CPN-400",
     "[CouponService] coupon condition not met couponId=CPN-AUT10 orderNo=20261018-00448 reason=MIN_AMOUNT_NOT_MET orderAmount=28900 minAmount=30000"),
    # --- CPN-410으로 해결 (3건) ---
    ("P28", "2026-10-04 15:55:07", "20261004-00301", "Phone", "Low", "Coupon", "", "CPN-410",  # ① 코드 없음
     "쿠폰이 적용이 안 돼요",
     "어제 받은 쿠폰인데 적용을 누르면 사용할 수 없는 쿠폰이라고만 나와요. 주문번호는 20261004-00301 이에요.",
     "WARN", "CPN-410",
     "[CouponService] expired coupon used couponId=CPN-WELCOME24H orderNo=20261004-00301 expiredAt=2026-10-04T05:59:59Z"),
    ("P29", "2026-10-22 00:00:01", "20261021-00999", "Web", "Low", "Coupon", "CPN-410", "CPN-410",
     "자정 전에 썼는데 만료라고 해요",
     "쿠폰 마감일 밤 11시 58분에 결제했는데 만료됐다고(CPN-410) 나와요.",
     "WARN", "CPN-410",
     "[CouponService] expired coupon used couponId=CPN-OCT21 orderNo=20261021-00999 expiredAt=2026-10-21T14:59:59Z requestedAt=2026-10-21T14:58:40Z processedAt=2026-10-21T15:00:01Z"),
    ("P30", "2026-10-29 14:05:16", "20261029-00512", "Email", "Low", "Coupon", "CPN-410", "CPN-410",
     "만료된 쿠폰 재발급 돼요?",
     "쿠폰이 만료됐다고(CPN-410) 나오는데 앱 알림에는 아직 쓸 수 있다고 떴어요.",
     "WARN", "CPN-410",
     "[CouponService] expired coupon used couponId=CPN-PUSH1029 orderNo=20261029-00512 expiredAt=2026-10-28T14:59:59Z"),
]

# ---------------------------------------------------------------------------
# 3. 테스트용 새 Case 20건 (Status=New, Expected_SOP 채움). 2주 차 Trigger 뒤에 넣는다.
#    (번호, 주문번호, Origin, Priority, Category, Case의 오류 코드, 정답 SOP 코드, 제목, 내용,
#     로그 목록[(시각 KST, 레벨, 로그 오류 코드, 메시지), ...])
#    평범 12 (T01~T12) · 코드 없음 3 (T13~T15, T15는 주문번호도 없음) · 분류 틀림 2 (T16, T17)
#    원인 같음 2 (T18 SHP-404→SHP-408, T19 ORD-500→PAY-503) · 소문자 1 (T20)
# ---------------------------------------------------------------------------
TEST = [
    ("T01", "20261103-00021", "Web", "High", "Payment", "PAY-503", "PAY-503",
     "결제 서버 응답이 없다고 나와요",
     "결제하려는데 PAY-503 결제 서버 응답 없음이라고 떠요. 카드 승인 문자는 왔어요.",
     [("2026-11-03 10:11:40", "WARN", "PAY-503",
       "[PaymentService] PG approval response slow elapsed=21000ms orderNo=20261103-00021 pg=PG-A"),
      ("2026-11-03 10:12:10", "ERROR", "PAY-503",
       "[PaymentService] PG approval request timed out after 30000ms orderNo=20261103-00021 pg=PG-A status=PENDING")]),
    ("T02", "20261107-00003", "Phone", "High", "Payment", "PAY-503", "PAY-503",
     "새벽에 결제가 안 됐어요",
     "새벽 세일에서 결제하는데 결제 서버 응답 없음(PAY-503)이 떠요. 세 번 해봤어요.",
     [("2026-11-07 01:30:22", "ERROR", "PAY-503",
       "[PaymentService] PG gateway unreachable (connect timeout 10000ms) orderNo=20261107-00003 pg=PG-A retry=3")]),
    ("T03", "20261104-00188", "Web", "Medium", "Payment", "PAY-401", "PAY-401",
     "카드 인증 실패(PAY-401)가 떠요",
     "카드 인증 단계에서 실패라고 나와요. 다른 쇼핑몰에서는 되는 카드예요.",
     [("2026-11-04 13:05:17", "ERROR", "PAY-401",
       "[PaymentService] card authentication failed orderNo=20261104-00188 issuerCode=14 reason=INVALID_CARD_NUMBER")]),
    ("T04", "20261104-00402", "Email", "Medium", "Order", "ORD-409", "ORD-409",
     "재고 부족이라며 주문이 실패했어요",
     "재고 있음으로 나오는 상품인데 주문하니 ORD-409 재고 부족이래요.",
     [("2026-11-04 16:22:30", "WARN", "ORD-409",
       "[InventoryService] low stock sku=SKU-10483 available=1 reserved=1 orderNo=20261104-00402"),
      ("2026-11-04 16:22:49", "ERROR", "ORD-409",
       "[OrderService] insufficient stock sku=SKU-10483 requested=1 available=0 orderNo=20261104-00402")]),
    ("T05", "20261105-00257", "Web", "High", "Order", "ORD-500", "ORD-500",
     "주문 저장 오류 ORD-500",
     "주문 완료를 누르면 ORD-500 오류가 나요. 두 번 시도했는데 똑같아요.",
     [("2026-11-05 11:48:03", "ERROR", "ORD-500",
       "[OrderService] order save failed orderNo=20261105-00257 cause=DeadlockLoserDataAccessException ORDER_ITEM rollback=true")]),
    ("T06", "20261105-00390", "Phone", "Low", "Shipping", "SHP-404", "SHP-404",
     "송장번호 조회가 안 돼요(SHP-404)",
     "배송 조회를 누르면 송장번호를 찾을 수 없다고 나와요.",
     [("2026-11-05 15:30:41", "ERROR", "SHP-404",
       "[ShippingService] tracking number not found orderNo=20261105-00390 carrier=CARRIER-A invoiceNo=null")]),
    ("T07", "20261108-00044", "Web", "Low", "Shipping", "SHP-404", "SHP-404",
     "배송 조회하면 송장이 없대요",
     "배송 조회 페이지에서 SHP-404 오류가 떠요. 출고 문자는 받았어요.",
     [("2026-11-08 09:40:12", "ERROR", "SHP-404",
       "[ShippingService] tracking number not found orderNo=20261108-00044 carrier=CARRIER-C invoiceNo=null")]),
    ("T08", "20261106-00118", "Email", "Low", "Shipping", "SHP-408", "SHP-408",
     "배송 상태가 갱신이 안 돼요",
     "이틀째 배송중인데 택배사는 배달 완료라고 해요. 오류 코드 SHP-408.",
     [("2026-11-06 06:40:00", "WARN", "SHP-408",
       "[CarrierSyncBatch] job CARRIER_SYNC_0600 delayed 40 min carrier=CARRIER-A orderNo=20261106-00118"),
      ("2026-11-06 10:05:28", "ERROR", "SHP-408",
       "[CarrierSyncBatch] carrier status sync failed orderNo=20261106-00118 carrier=CARRIER-A httpStatus=502 job=CARRIER_SYNC_1000")]),
    ("T09", "", "Phone", "Medium", "Login", "LGN-401", "LGN-401",
     "계정이 잠겼어요(LGN-401)",
     "비밀번호를 여러 번 틀려서 계정이 잠겼어요. 풀어 주세요.",
     [("2026-11-03 19:20:36", "WARN", "LGN-401",
       "[AuthService] account locked after 5 failed attempts memberId=M412006 ip=203.0.113.58")]),
    ("T10", "", "Web", "High", "Login", "LGN-503", "LGN-503",
     "간편 로그인이 안 돼요(LGN-503)",
     "간편 로그인을 누르면 LGN-503이라고 뜨고 첫 화면으로 돌아가요.",
     [("2026-11-06 21:10:09", "ERROR", "LGN-503",
       "[AuthService] social login provider unavailable provider=SOCIAL-A httpStatus=503 memberId=M455120")]),
    ("T11", "20261107-00512", "Web", "Low", "Coupon", "CPN-400", "CPN-400",
     "쿠폰 사용 조건이 안 맞는다고 해요(CPN-400)",
     "대상 상품이 아니라고 나오는데 쿠폰 설명에는 전 상품이라고 되어 있어요.",
     [("2026-11-07 14:00:51", "WARN", "CPN-400",
       "[CouponService] coupon condition not met couponId=CPN-NOV15 orderNo=20261107-00512 reason=PRODUCT_NOT_ELIGIBLE sku=SKU-55010")]),
    ("T12", "20261108-00230", "Phone", "Low", "Coupon", "CPN-410", "CPN-410",
     "쿠폰이 만료됐대요(CPN-410)",
     "오늘까지라고 알고 있던 쿠폰인데 만료됐다고 나와요.",
     [("2026-11-08 12:35:14", "WARN", "CPN-410",
       "[CouponService] expired coupon used couponId=CPN-WEEKEND orderNo=20261108-00230 expiredAt=2026-11-07T14:59:59Z")]),
    # --- 코드 없음 3 ---
    ("T13", "20261104-00615", "Phone", "Medium", "Shipping", "", "SHP-404",
     "배송 조회가 안 돼요",
     "배송 조회를 누르면 아무것도 안 나와요. 주문번호 20261104-00615 이에요.",
     [("2026-11-04 18:40:27", "ERROR", "SHP-404",
       "[ShippingService] tracking number not found orderNo=20261104-00615 carrier=CARRIER-B invoiceNo=null")]),
    ("T14", "20261106-00321", "Web", "Low", "Coupon", "", "CPN-400",
     "쿠폰 넣었는데 할인이 안 됐어요",
     "쿠폰을 넣고 결제했는데 할인이 안 된 금액으로 결제됐어요.",
     [("2026-11-06 13:15:33", "WARN", "CPN-400",
       "[CouponService] coupon condition not met couponId=CPN-NOV15 orderNo=20261106-00321 reason=MIN_AMOUNT_NOT_MET orderAmount=14500 minAmount=15000")]),
    ("T15", "", "Email", "Medium", "Login", "", "LGN-503",  # 코드도 주문번호도 없음
     "로그인이 안 돼요",
     "간편 로그인으로 들어가려는데 계속 오류가 나고 첫 화면으로 돌아가요.",
     [("2026-11-07 20:45:58", "ERROR", "LGN-503",
       "[AuthService] social login provider timeout provider=SOCIAL-B elapsed=15000ms memberId=M498777")]),
    # --- 분류 틀림 2 ---
    ("T16", "20261103-00077", "Phone", "Medium", "Shipping", "ORD-409", "ORD-409",
     "배송이 안 와요",
     "주문한 지 이틀인데 배송 준비중에서 안 넘어가요. 주문 내역에 ORD-409라고 떠 있어요.",
     [("2026-11-03 09:12:44", "ERROR", "ORD-409",
       "[OrderService] insufficient stock after payment sku=SKU-20917 requested=1 available=0 orderNo=20261103-00077 action=AUTO_CANCEL")]),
    ("T17", "20261108-00466", "Web", "Low", "Payment", "CPN-410", "CPN-410",
     "결제할 때 할인이 안 돼요",
     "결제 화면에서 할인이 적용 안 되고 CPN-410이라고 떠요.",
     [("2026-11-08 17:25:06", "WARN", "CPN-410",
       "[CouponService] expired coupon used couponId=CPN-FIRSTBUY orderNo=20261108-00466 expiredAt=2026-11-05T14:59:59Z")]),
    # --- 원인 같음 2 ---
    ("T18", "20261106-00059", "Web", "Medium", "Shipping", "SHP-404", "SHP-408",
     "송장번호를 찾을 수 없대요",
     "출고 문자는 어제 왔는데 배송 조회하면 SHP-404 송장번호 없음이라고 나와요.",
     [("2026-11-06 06:50:00", "WARN", "SHP-408",
       "[CarrierSyncBatch] invoice feed from CARRIER-B delayed 50 min, tracking status pending orderNo=20261106-00059"),
      ("2026-11-06 08:50:19", "ERROR", "SHP-404",
       "[ShippingService] tracking number not found orderNo=20261106-00059 carrier=CARRIER-B invoiceNo=null note=carrier batch CARRIER-B delayed 50 min, invoice feed pending")]),
    ("T19", "20261103-00277", "Phone", "High", "Order", "ORD-500", "PAY-503",
     "주문 오류가 났는데 결제는 됐어요",
     "주문 저장 중 오류(ORD-500)라고 떴는데 카드 승인 문자는 왔어요. 주문 내역에는 없어요.",
     [("2026-11-03 14:32:58", "WARN", "PAY-503",
       "[PaymentService] PG approval response slow elapsed=28000ms orderNo=20261103-00277 pg=PG-A"),
      ("2026-11-03 14:33:27", "ERROR", "ORD-500",
       "[OrderService] order save failed orderNo=20261103-00277 cause=payment approval response timeout (PG latency 30800ms) rollback=true")]),
    # --- 소문자 1 ---
    ("T20", "20261105-00588", "Email", "Medium", "Payment", "pay-401", "PAY-401",
     "결제 오류 pay-401",
     "결제하면 pay-401 이라고 뜨고 안 돼요. 카드 유효기간은 확인했어요.",
     [("2026-11-05 20:05:50", "ERROR", "PAY-401",
       "[PaymentService] card authentication failed orderNo=20261105-00588 issuerCode=54 reason=EXPIRED_CARD")]),
]

# ---------------------------------------------------------------------------
# 4. 어떤 Case와도 안 맞는 로그 5줄 (Trigger가 엉뚱한 로그를 붙이지 않는지 확인용)
#    (시각 KST, 레벨, 오류 코드, 주문번호, 메시지)
#    - U3는 SOP가 없는 오류 코드(SRCH-500). 처음 보는 코드도 저장돼야 한다.
#    - U3, U5는 주문번호가 비어 있다. 주문번호가 빈 Case(Login 건)와 빈 값끼리 붙으면 안 된다.
# ---------------------------------------------------------------------------
UNMATCHED = [
    ("2026-11-02 11:20:34", "ERROR", "PAY-503", "20261102-00140",
     "[PaymentService] PG approval request timed out after 30000ms orderNo=20261102-00140 pg=PG-A status=PENDING"),
    ("2026-11-03 09:05:12", "WARN", "ORD-409", "20261103-00009",
     "[InventoryService] low stock sku=SKU-77001 available=2 reserved=2 orderNo=20261103-00009"),
    ("2026-11-04 22:15:47", "ERROR", "SRCH-500", "",
     "[SearchService] search index query failed cluster=search-1 httpStatus=500 keyword=winter coat"),
    ("2026-11-05 06:00:03", "WARN", "SHP-408", "20261105-00001",
     "[CarrierSyncBatch] job CARRIER_SYNC_0600 finished with pending invoices carrier=CARRIER-C orderNo=20261105-00001"),
    ("2026-11-08 23:40:29", "ERROR", "LGN-503", "",
     "[AuthService] social login provider unavailable provider=SOCIAL-B httpStatus=503 memberId=M501200"),
]


# ---------------------------------------------------------------------------
# 검증: 건수, 연결, 길이, 선택 목록 철자
# ---------------------------------------------------------------------------
CATEGORIES = {"Payment", "Order", "Shipping", "Login", "Coupon"}
ORIGINS = {"Phone", "Email", "Web"}
PRIORITIES = {"High", "Medium", "Low"}
LEVELS = {"ERROR", "WARN"}


def check(cond, msg):
    if not cond:
        sys.exit(f"검증 실패: {msg}")


def validate(logs):
    check(len(SOPS) == 10, "SOP는 10건이어야 한다")
    check(len(SOP_CODES) == 10, "SOP 오류 코드가 겹친다")
    check(len(PAST) == 30, f"과거 Case는 30건이어야 한다 (지금 {len(PAST)})")
    check(len(TEST) == 20, f"테스트 Case는 20건이어야 한다 (지금 {len(TEST)})")
    check(len(logs) == 60, f"로그는 60줄이어야 한다 (지금 {len(logs)})")

    for code, cat, name, steps in SOPS:
        check(cat in CATEGORIES, f"SOP {code} 분류 철자: {cat}")
        check(len(code) <= 20 and len(name) <= 80, f"SOP {code} 길이")

    orders = []
    for p in PAST:
        pid, _, order, origin, prio, cat, code, resolved, subject, desc, lv, lcode, msg = p
        check(resolved in SOP_CODES, f"{pid} 해결 SOP {resolved} 없음")
        check(cat in CATEGORIES and origin in ORIGINS and prio in PRIORITIES, f"{pid} 선택 목록 철자")
        check((cat == "Login") == (order == ""), f"{pid}: Login 건만 주문번호가 비어야 한다")
        check(len(code) <= 20 and len(order) <= 20 and len(subject) <= 255, f"{pid} 길이")
        check(lv in LEVELS and len(msg) <= 2000, f"{pid} 로그")
        if order:
            check(order in msg, f"{pid} 로그 메시지에 주문번호가 없다")
            orders.append(order)
    for t in TEST:
        tid, order, origin, prio, cat, code, expected, subject, desc, tlogs = t
        check(expected in SOP_CODES, f"{tid} 정답 SOP {expected} 없음")
        check(cat in CATEGORIES and origin in ORIGINS and prio in PRIORITIES, f"{tid} 선택 목록 철자")
        check((cat == "Login") == (order == ""), f"{tid}: Login 건만 주문번호가 비어야 한다")
        check(len(tlogs) >= 1, f"{tid} 로그 없음")
        for (_, lv, lcode, msg) in tlogs:
            check(lv in LEVELS and len(msg) <= 2000, f"{tid} 로그")
            if order:
                check(order in msg, f"{tid} 로그 메시지에 주문번호가 없다")
        if order:
            orders.append(order)
    check(len(orders) == len(set(orders)), "주문번호가 겹친다")
    for (_, lv, code, order, msg) in UNMATCHED:
        check(order not in orders or order == "", f"안 맞는 로그의 주문번호 {order}가 Case에 있다")
        check(lv in LEVELS, "안 맞는 로그 레벨 철자")


def build_logs():
    logs = []  # (utc 시각, 레벨, 코드, 주문번호, 메시지, 정렬용 KST 문자열)
    for p in PAST:
        pid, when, order, *_rest = p
        lv, lcode, msg = p[10], p[11], p[12]
        logs.append((when, lv, lcode, order, msg))
    for t in TEST:
        order = t[1]
        for (when, lv, lcode, msg) in t[9]:
            logs.append((when, lv, lcode, order, msg))
    for (when, lv, lcode, order, msg) in UNMATCHED:
        logs.append((when, lv, lcode, order, msg))
    logs.sort(key=lambda r: r[0])  # 시간순. 자동 번호 LOG-0001…이 대략 시간순이 되게
    return logs


def write_csv(path, header, rows):
    with open(path, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(header)
        w.writerows(rows)


def main():
    logs = build_logs()
    validate(logs)
    OUT.mkdir(exist_ok=True)

    write_csv(OUT / "sop.csv",
              ["Name", "Category__c", "Error_Code__c", "Steps__c"],
              [(name, cat, code, steps) for code, cat, name, steps in SOPS])

    # Resolved_SOP__r.Error_Code__c: SOP의 외부 ID(오류 코드)로 조회 관계를 연결한다.
    write_csv(OUT / "past_cases.csv",
              ["Subject", "Description", "Status", "Origin", "Priority", "Category__c",
               "Error_Code__c", "Order_Number__c", "Resolved_SOP__r.Error_Code__c"],
              [(p[8], p[9], "Closed", p[3], p[4], p[5], p[6], p[2], p[7]) for p in PAST])

    write_csv(OUT / "test_cases.csv",
              ["Subject", "Description", "Status", "Origin", "Priority", "Category__c",
               "Error_Code__c", "Order_Number__c", "Expected_SOP__r.Error_Code__c"],
              [(t[7], t[8], "New", t[2], t[3], t[4], t[5], t[1], t[6]) for t in TEST])

    # Case__c는 비워 둔다. 2주 차 Trigger가 주문번호로 찾아 채운다.
    write_csv(OUT / "incident_logs.csv",
              ["Occurred_At__c", "Log_Level__c", "Error_Code__c", "Order_Number__c", "Message__c"],
              [(utc(when), lv, code, order, msg) for (when, lv, code, order, msg) in logs])

    # 요약 출력
    from collections import Counter
    resolved = Counter(p[7] for p in PAST)
    expected = Counter(t[6] for t in TEST)
    print(f"sop.csv            {len(SOPS):>3}건")
    print(f"past_cases.csv     {len(PAST):>3}건  (Status=Closed, Resolved_SOP 전부 채움)")
    print(f"test_cases.csv     {len(TEST):>3}건  (Status=New, Expected_SOP 전부 채움, 아직 넣지 않음)")
    print(f"incident_logs.csv  {len(logs):>3}줄  (과거 30 + 테스트 25 + 안 맞는 5)")
    print()
    print("코드       과거 Case 해결 수   테스트 Case 정답 수")
    for code, *_ in SOPS:
        print(f"{code:<10} {resolved[code]:>8}            {expected[code]:>6}")


if __name__ == "__main__":
    main()
