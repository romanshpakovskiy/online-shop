# Общие помощники демо-сценариев (scripts/demo-*.sh). Только POSIX sh, curl и стандартные
# утилиты: демо-сценарии должны работать на машине, где есть Docker и make, без jq/python.

SHOP_URL=${SHOP_URL:-http://localhost:8080}
OPERATOR_URL=${OPERATOR_URL:-http://localhost:8081}
CUSTOMER_ID=${CUSTOMER_ID:-roman}

command -v curl >/dev/null 2>&1 || {
    echo "ОШИБКА: нужен curl" >&2
    exit 1
}

TMP_DIR=$(mktemp -d 2>/dev/null || mktemp -d -t shop-demo)
HTTP_STATUS=""
HTTP_BODY=""

cleanup() {
    rm -rf "$TMP_DIR"
}

say() {
    printf '%s\n' "$*"
}

fail() {
    printf 'ОШИБКА: %s\n' "$*" >&2
    exit 1
}

# request METHOD URL [curl args...] — результат в HTTP_STATUS (код) и HTTP_BODY (тело).
request() {
    method=$1
    url=$2
    shift 2
    HTTP_STATUS=$(curl -sS -X "$method" -o "$TMP_DIR/body" -w '%{http_code}' "$@" "$url") ||
        fail "не удалось выполнить $method $url"
    HTTP_BODY=$(cat "$TMP_DIR/body")
}

wait_for_health() {
    name=$1
    url=$2
    attempt=0
    while [ "$attempt" -lt 60 ]; do
        code=$(curl -sS -o /dev/null -w '%{http_code}' "$url" 2>/dev/null || true)
        if [ "$code" = "200" ]; then
            return 0
        fi
        attempt=$((attempt + 1))
        sleep 1
    done
    fail "$name не готов по $url — сначала поднимите демо: make up"
}

check_stack() {
    wait_for_health "shop-api" "$SHOP_URL/actuator/health/readiness"
    wait_for_health "operator-mock" "$OPERATOR_URL/actuator/health/readiness"
}

# Простое чтение поля из плоского JSON ответа API (ответы магазина и мока — без вложенности
# в нужных полях). Для строк возвращает значение, для чисел/логических — текст значения.
json_string() {
    printf '%s' "$1" | sed -n "s/.*\"$2\":\"\([^\"]*\)\".*/\1/p"
}

json_number() {
    printf '%s' "$1" | sed -n "s/.*\"$2\":\([0-9][0-9]*\).*/\1/p"
}

# faults PUT /admin/faults с переданным JSON (частичное обновление режимов).
faults_put() {
    request PUT "$OPERATOR_URL/admin/faults" \
        -H 'Content-Type: application/json' \
        -d "$1"
    [ "$HTTP_STATUS" = "200" ] || fail "PUT /admin/faults вернул HTTP $HTTP_STATUS: $HTTP_BODY"
}

reset_faults() {
    curl -sS -X PUT "$OPERATOR_URL/admin/faults" \
        -H 'Content-Type: application/json' \
        -d '{"confirm_delay_ms":null,"webhook_delay_ms":null,"webhook_drop":false,"webhook_duplicate":false,"hold_delivery":false}' \
        >/dev/null 2>&1 || true
}

shop_get() {
    request GET "$SHOP_URL$1" -H "X-Customer-Id: $CUSTOMER_ID"
}

shop_account_available() {
    shop_get /api/account
    [ "$HTTP_STATUS" = "200" ] || fail "GET /api/account вернул HTTP $HTTP_STATUS: $HTTP_BODY"
    value=$(json_number "$HTTP_BODY" available_minor)
    [ -n "$value" ] || fail "в ответе GET /api/account нет available_minor: $HTTP_BODY"
    printf '%s' "$value"
}

shop_create_topup() {
    key=$1
    amount=$2
    request POST "$SHOP_URL/api/topups" \
        -H "X-Customer-Id: $CUSTOMER_ID" \
        -H "Idempotency-Key: $key" \
        -H 'Content-Type: application/json' \
        -d "{\"amount_minor\":$amount,\"method\":\"CARD\"}"
    [ "$HTTP_STATUS" = "201" ] || fail "POST /api/topups вернул HTTP $HTTP_STATUS: $HTTP_BODY"
    topup_id=$(json_string "$HTTP_BODY" id)
    [ -n "$topup_id" ] || fail "в ответе POST /api/topups нет id: $HTTP_BODY"
    printf '%s' "$topup_id"
}

shop_confirm_topup() {
    topup_id=$1
    request POST "$SHOP_URL/api/topups/$topup_id/confirm" -H "X-Customer-Id: $CUSTOMER_ID"
    [ "$HTTP_STATUS" = "200" ] || fail "POST /api/topups/$topup_id/confirm вернул HTTP $HTTP_STATUS: $HTTP_BODY"
}

shop_topup_body() {
    topup_id=$1
    shop_get "/api/topups/$topup_id"
    [ "$HTTP_STATUS" = "200" ] || fail "GET /api/topups/$topup_id вернул HTTP $HTTP_STATUS: $HTTP_BODY"
    printf '%s' "$HTTP_BODY"
}

# Ждёт у оператора статус SUCCESS по ссылке магазина (таймаут в секундах).
wait_operator_success() {
    topup_id=$1
    timeout=$2
    attempt=0
    while [ "$attempt" -lt "$timeout" ]; do
        request GET "$OPERATOR_URL/operator/operations/by-reference/$topup_id"
        if [ "$HTTP_STATUS" = "200" ]; then
            status=$(json_string "$HTTP_BODY" status)
            if [ "$status" = "SUCCESS" ]; then
                return 0
            fi
        fi
        attempt=$((attempt + 1))
        sleep 1
    done
    fail "оператор не довёл платёж по пополнению $topup_id до SUCCESS за ${timeout}с"
}

metric_value() {
    name=$1
    tag=${2:-}
    curl -sS "$SHOP_URL/actuator/prometheus" | awk -v name="$name" -v tag="$tag" '
        index($1, name "{") == 1 && (tag == "" || index($0, tag) > 0) { print $2; exit }
    '
}
