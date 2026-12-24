#!/bin/sh
# Демо AC-10: у Романа $100 и два неоплаченных заказа по $80. Два одновременных запроса
# оплаты разными ключами: ровно один успешен (201), второй — 409 INSUFFICIENT_FUNDS
# с missing_minor = $60; баланс $20, один заказ оплачен, ни один не оплачен дважды.
# Нужен свежий демо-стенд (`make down && make up`): сценарий меняет демо-данные Романа.
set -eu
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
. "$SCRIPT_DIR/demo-lib.sh"

trap cleanup EXIT INT TERM

check_stack
CUSTOMER_ID=roman

shop_get /api/account
[ "$HTTP_STATUS" = "200" ] || fail "GET /api/account вернул HTTP $HTTP_STATUS: $HTTP_BODY"
balance=$(json_number "$HTTP_BODY" available_minor)
if [ "$balance" != "10000" ]; then
    fail "нужен свежий демо-стенд: у Романа должно быть 10000 минорных (\$100,00), сейчас $balance. Перезапустите: make down && make up"
fi

shop_get /api/orders
[ "$HTTP_STATUS" = "200" ] || fail "GET /api/orders вернул HTTP $HTTP_STATUS: $HTTP_BODY"
case "$HTTP_BODY" in
    *'"id":"1048","customer_id":"roman","status":"NEW"'*) ;;
    *) fail "нужен свежий демо-стенд: заказ #1048 Романа должен быть NEW. Перезапустите: make down && make up" ;;
esac
case "$HTTP_BODY" in
    *'"id":"1049","customer_id":"roman","status":"NEW"'*) ;;
    *) fail "нужен свежий демо-стенд: заказ #1049 Романа должен быть NEW. Перезапустите: make down && make up" ;;
esac

STAMP=$(date +%s)
key_a="demo-concurrent-$STAMP-a-$$"
key_b="demo-concurrent-$STAMP-b-$$"
say "Роман: $balance минорных, два заказа #1048 и #1049 по 8000. Отправляем две оплаты одновременно."

curl -sS -X POST "$SHOP_URL/api/orders/1048/payment" \
    -H 'X-Customer-Id: roman' -H "Idempotency-Key: $key_a" \
    -o "$TMP_DIR/order-a.json" -w '%{http_code}' > "$TMP_DIR/order-a.code" &
pid_a=$!
curl -sS -X POST "$SHOP_URL/api/orders/1049/payment" \
    -H 'X-Customer-Id: roman' -H "Idempotency-Key: $key_b" \
    -o "$TMP_DIR/order-b.json" -w '%{http_code}' > "$TMP_DIR/order-b.code" &
pid_b=$!
wait "$pid_a" || fail "запрос оплаты #1048 не выполнен (curl)"
wait "$pid_b" || fail "запрос оплаты #1049 не выполнен (curl)"

code_a=$(tr -d '\n' < "$TMP_DIR/order-a.code")
code_b=$(tr -d '\n' < "$TMP_DIR/order-b.code")
body_a=$(cat "$TMP_DIR/order-a.json")
body_b=$(cat "$TMP_DIR/order-b.json")

say "заказ #1048 -> HTTP $code_a: $body_a"
say "заказ #1049 -> HTTP $code_b: $body_b"

if [ "$code_a" = "201" ] && [ "$code_b" = "409" ]; then
    paid_order=1048
    declined_order=1049
    declined_body=$body_b
elif [ "$code_b" = "201" ] && [ "$code_a" = "409" ]; then
    paid_order=1049
    declined_order=1048
    declined_body=$body_a
else
    fail "ожидался ровно один 201 и один 409, получено: #1048=$code_a, #1049=$code_b"
fi

case "$declined_body" in
    *'"code":"INSUFFICIENT_FUNDS"'*) ;;
    *) fail "отклонённый запрос должен вернуть INSUFFICIENT_FUNDS: $declined_body" ;;
esac
missing=$(json_number "$declined_body" missing_minor)
[ "$missing" = "6000" ] ||
    fail "недостающая сумма должна быть 6000 минорных (\$60,00), получено: $declined_body"
say "OK: заказ #$paid_order оплачен, заказ #$declined_order отклонён (INSUFFICIENT_FUNDS, missing_minor=$missing)"

shop_get /api/account
[ "$HTTP_STATUS" = "200" ] || fail "GET /api/account вернул HTTP $HTTP_STATUS: $HTTP_BODY"
final_balance=$(json_number "$HTTP_BODY" available_minor)
[ "$final_balance" = "2000" ] ||
    fail "баланс должен стать 2000 минорных (\$20,00), получено: $HTTP_BODY"

shop_get /api/orders
[ "$HTTP_STATUS" = "200" ] || fail "GET /api/orders вернул HTTP $HTTP_STATUS: $HTTP_BODY"
case "$HTTP_BODY" in
    *"\"id\":\"$paid_order\",\"customer_id\":\"roman\",\"status\":\"PAID\""*) ;;
    *) fail "оплаченный заказ #$paid_order должен иметь статус PAID: $HTTP_BODY" ;;
esac
case "$HTTP_BODY" in
    *"\"id\":\"$declined_order\",\"customer_id\":\"roman\",\"status\":\"NEW\""*) ;;
    *) fail "отклонённый заказ #$declined_order должен остаться NEW: $HTTP_BODY" ;;
esac

shop_get '/api/history?type=ORDER_PAYMENT&limit=10'
[ "$HTTP_STATUS" = "200" ] || fail "GET /api/history вернул HTTP $HTTP_STATUS: $HTTP_BODY"
history_available=$(json_number "$HTTP_BODY" available_minor)
[ "$history_available" = "2000" ] ||
    fail "доступный баланс в истории должен совпадать с балансом счёта: $HTTP_BODY"

say "OK: баланс $final_balance минорных (\$20,00), заказ #$paid_order PAID, заказ #$declined_order NEW, баланс совпадает с историей."
