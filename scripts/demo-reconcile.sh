#!/bin/sh
# Демо сверки: оба режима доставки вебхуков и поздний повтор (AC-03, AC-06, AC-07, AC-08).
#   Сценарий 1 — webhook_drop выключен: вебхук доставляет сам магазин (source=WEBHOOK).
#   Сценарий 2 — webhook_drop включён: вебхук потерян, плановая сверка восстанавливает
#                пополнение (source=RECONCILIATION, запуск SCHEDULED).
#   Сценарий 3 — поздний повтор потерянного вебхука не меняет баланс и источник.
# Запускать при поднятом демо (`make up`). Режимы сбоев сбрасываются на входе и выходе.
set -eu
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
. "$SCRIPT_DIR/demo-lib.sh"

trap 'reset_faults; cleanup' EXIT INT TERM

check_stack
reset_faults

AMOUNT_MINOR=${DEMO_AMOUNT_MINOR:-1000}
STAMP=$(date +%s)
say "Демо сверки: покупатель $CUSTOMER_ID, сумма пополнения $AMOUNT_MINOR минорных единиц"

say ""
say "== 1. Вебхук доставляется: webhook_drop выключен =="
scenario_one_ok=0
try=1
while [ "$try" -le 3 ] && [ "$scenario_one_ok" -eq 0 ]; do
    before=$(shop_account_available)
    key="demo-webhook-$STAMP-$$-$try"
    topup_id=$(shop_create_topup "$key" "$AMOUNT_MINOR")
    say "создано пополнение #$topup_id (ключ $key)"
    shop_confirm_topup "$topup_id"

    attempt=0
    credited=""
    while [ "$attempt" -lt 20 ]; do
        body=$(shop_topup_body "$topup_id")
        status=$(json_string "$body" status)
        if [ "$status" = "CREDITED" ]; then
            credited=$body
            break
        fi
        if [ "$status" = "FAILED" ]; then
            fail "пополнение #$topup_id неожиданно завершилось FAILED: $body"
        fi
        attempt=$((attempt + 1))
        sleep 1
    done
    [ -n "$credited" ] || fail "пополнение #$topup_id не зачислено за 20с"

    source=$(json_string "$credited" source)
    after=$(shop_account_available)
    [ "$after" = "$((before + AMOUNT_MINOR))" ] ||
        fail "баланс после зачисления не вырос на $AMOUNT_MINOR: $before -> $after"
    if [ "$source" = "WEBHOOK" ]; then
        case "$credited" in
            *'"reconciliation_run_id":null'*) ;;
            *) fail "зачисление вебхуком не должно ссылаться на цикл сверки: $credited" ;;
        esac
        say "OK: source=WEBHOOK, reconciliation_run_id=null, баланс $before -> $after"
        scenario_one_ok=1
    elif [ "$source" = "RECONCILIATION" ]; then
        say "плановая сверка успела раньше вебхука при webhook_drop=false (source=RECONCILIATION); повторяем наблюдение"
        try=$((try + 1))
    else
        fail "неожиданный результат зачисления: $credited"
    fi
done
[ "$scenario_one_ok" -eq 1 ] ||
    fail "не удалось получить зачисление вебхуком (source=WEBHOOK) за 3 попытки"

say ""
say "== 2. Вебхук потерян: webhook_drop включён, восстановление плановой сверкой =="
faults_put '{"webhook_drop":true}'
before=$(shop_account_available)
key="demo-lost-$STAMP-$$"
topup_id=$(shop_create_topup "$key" "$AMOUNT_MINOR")
say "создано пополнение #$topup_id (ключ $key), режим webhook_drop=true"
shop_confirm_topup "$topup_id"
wait_operator_success "$topup_id" 20

body=$(shop_topup_body "$topup_id")
status=$(json_string "$body" status)
mid=$(shop_account_available)
if [ "$status" = "PROCESSING" ]; then
    [ "$mid" = "$before" ] || fail "баланс изменился без вебхука и сверки: $before -> $mid"
    say "оператор провёл платёж (SUCCESS), магазин ждёт в PROCESSING, баланс $mid"
elif [ "$status" = "CREDITED" ]; then
    source=$(json_string "$body" source)
    [ "$source" = "RECONCILIATION" ] ||
        fail "при потерянном вебхуке зачисление должно быть сверкой: $body"
    say "оператор провёл платёж (SUCCESS), плановая сверка успела зачислить его до проверки"
else
    fail "при потерянном вебхуке пополнение #$topup_id должно ждать сверки: $body"
fi

started=$(date +%s)
credited=""
attempt=0
while [ "$attempt" -lt 45 ]; do
    body=$(shop_topup_body "$topup_id")
    status=$(json_string "$body" status)
    if [ "$status" = "CREDITED" ]; then
        credited=$body
        break
    fi
    attempt=$((attempt + 1))
    sleep 1
done
elapsed=$(($(date +%s) - started))
[ -n "$credited" ] ||
    fail "плановая сверка не восстановила пополнение #$topup_id за 45с (интервал сверки 20с)"

source=$(json_string "$credited" source)
[ "$source" = "RECONCILIATION" ] || fail "ожидался источник RECONCILIATION, получено: $credited"
run_id=$(json_string "$credited" reconciliation_run_id)
[ -n "$run_id" ] || fail "у восстановленного пополнения нет reconciliation_run_id: $credited"
after=$(shop_account_available)
[ "$after" = "$((before + AMOUNT_MINOR))" ] ||
    fail "баланс после сверки не вырос на $AMOUNT_MINOR: $before -> $after"

request GET "$SHOP_URL/api/reconciliation/runs?limit=5"
[ "$HTTP_STATUS" = "200" ] || fail "GET /api/reconciliation/runs вернул HTTP $HTTP_STATUS: $HTTP_BODY"
run_record=$(printf '%s' "$HTTP_BODY" | tr '}' '\n' | grep "\"id\":\"$run_id\"" || true)
[ -n "$run_record" ] || fail "цикл сверки #$run_id не найден в журнале: $HTTP_BODY"
case "$run_record" in
    *'"trigger":"SCHEDULED"'*) ;;
    *) fail "ожидался запуск SCHEDULED: $run_record" ;;
esac
case "$run_record" in
    *'"status":"DONE"'*) ;;
    *) fail "цикл сверки #$run_id не завершён DONE: $run_record" ;;
esac
request GET "$SHOP_URL/api/reconciliation/restored"
[ "$HTTP_STATUS" = "200" ] || fail "GET /api/reconciliation/restored вернул HTTP $HTTP_STATUS: $HTTP_BODY"
case "$HTTP_BODY" in
    *"\"topup_id\":\"$topup_id\""*) ;;
    *) fail "пополнение #$topup_id не попало в список восстановленных: $HTTP_BODY" ;;
esac
say "OK: source=RECONCILIATION, цикл #$run_id (SCHEDULED, DONE), восстановлено за ${elapsed}с, баланс $before -> $after"

say ""
say "== 3. Поздний повтор потерянного вебхука не меняет баланс =="
credited_before=$(shop_topup_body "$topup_id")
faults_put '{"webhook_drop":false}'
processed_before=$(metric_value webhook_processed_total 'result="ok"')
processed_before=${processed_before:-0}
request POST "$OPERATOR_URL/admin/payments/$topup_id/redeliver"
[ "$HTTP_STATUS" = "200" ] || fail "POST /admin/payments/$topup_id/redeliver вернул HTTP $HTTP_STATUS: $HTTP_BODY"
say "повторная доставка поставлена в очередь: $HTTP_BODY"

attempt=0
processed_after=$processed_before
while [ "$attempt" -lt 15 ]; do
    current=$(metric_value webhook_processed_total 'result="ok"')
    current=${current:-0}
    if [ "$current" != "$processed_before" ]; then
        processed_after=$current
        break
    fi
    attempt=$((attempt + 1))
    sleep 1
done
[ "$processed_after" != "$processed_before" ] ||
    fail "повторный вебхук не обработан за 15с (webhook_processed_total{result=\"ok\"} не вырос)"

balances=$(shop_account_available)
[ "$balances" = "$after" ] || fail "поздний вебхук изменил баланс: $after -> $balances"
credited_after=$(shop_topup_body "$topup_id")
[ "$credited_after" = "$credited_before" ] ||
    fail "поздний вебхук изменил пополнение: было $credited_before, стало $credited_after"
say "OK: вебхук обработан, пополнение и баланс $balances не изменились, источник остался RECONCILIATION"

reset_faults
say ""
say "Готово: оба режима (webhook_drop выключен и включён) и поздний повтор проверены."
