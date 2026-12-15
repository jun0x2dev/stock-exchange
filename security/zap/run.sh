#!/bin/bash
# 로컬에 띄운 stock-exchange를 OWASP ZAP으로 점검한다. 이 프로젝트의 로컬 환경에만 실행한다.
#   API     이 스크립트가 로그인할 주소 (기본 http://localhost:8080)
#   TARGET  ZAP 컨테이너가 접속할 주소 (기본 http://host.docker.internal:8080)
#   OUT     보고서를 남길 폴더 (기본 ./zap-out)
#   DOCKER, WORKDIR, DOCKER_NETWORK  docker 명령, 컨테이너에 붙일 OUT의 경로, 컨테이너 네트워크
#   EXCHANGE_DEMO_PASSWORD  체험용 사용자 demo의 비밀번호
# 결과: $OUT/zap-report.md, $OUT/zap-report.json
set -euo pipefail
API=${API:-http://localhost:8080}
TARGET=${TARGET:-http://host.docker.internal:8080}
OUT=${OUT:-./zap-out}
IMAGE=${ZAP_IMAGE:-zaproxy/zap-stable}
DOCKER=${DOCKER:-docker}
: "${EXCHANGE_DEMO_PASSWORD:?EXCHANGE_DEMO_PASSWORD를 설정하세요}"
mkdir -p "$OUT"
HEADERS=$(mktemp)
# 세션 값이 든 계획 파일은 실패해도 남기지 않는다.
trap 'rm -f "$HEADERS" "$OUT/plan.yaml"' EXIT
# 세션 쿠키는 Secure라 curl이 http 연결에서 저장하지 않는다. 응답 헤더에서 직접 읽는다.
cookie() { grep -i "^set-cookie: $1=" "$HEADERS" | tail -1 | sed -E "s/^[^=]*=([^;]*).*/\1/" | tr -d '\r'; }

# 로그인하고 세션 쿠키와 바뀐 CSRF 토큰을 받는다. 비밀번호는 출력하지 않는다.
curl -s -D "$HEADERS" -o /dev/null "$API/api/v1/auth/me"
XSRF=$(cookie XSRF-TOKEN)
curl -sf -D "$HEADERS" -o /dev/null -H "Cookie: XSRF-TOKEN=$XSRF" -H "X-XSRF-TOKEN: $XSRF" \
  --data-urlencode loginId=demo --data-urlencode "password=$EXCHANGE_DEMO_PASSWORD" "$API/api/v1/auth/login"
SESSION=$(cookie JSESSIONID)
XSRF=$(cookie XSRF-TOKEN)
call() { curl -sf -H "Cookie: JSESSIONID=$SESSION; XSRF-TOKEN=$XSRF" -H "X-XSRF-TOKEN: $XSRF" "$@"; }
ACCOUNT=$(call "$API/api/v1/accounts" | grep -o '"accountId":[0-9]*' | head -1 | cut -d: -f2)
STOCK=$(call "$API/api/v1/stocks" | grep -o '{[^}]*"status":"TRADABLE"[^}]*}' | head -1)
SYMBOL=$(echo "$STOCK" | grep -o '"symbol":"[^"]*"' | cut -d'"' -f4)
PRICE=$(echo "$STOCK" | grep -o '"lowerLimit":[0-9]*' | cut -d: -f2)
# 점검할 대기 주문 하나를 하한가 매수로 만든다. 체결되지 않고 남는다.
ORDER=$(call -H 'Content-Type: application/json' -H "Idempotency-Key: zap-seed-$(date +%s)" "$API/api/v1/orders" \
  -d "{\"accountId\":$ACCOUNT,\"symbol\":\"$SYMBOL\",\"side\":\"BUY\",\"orderType\":\"LIMIT\",\"price\":$PRICE,\"quantity\":1}" \
  | grep -o '"orderId":[0-9]*' | cut -d: -f2)
echo "account $ACCOUNT symbol $SYMBOL order $ORDER"

sed -e "s|@TARGET@|$TARGET|g" -e "s|@SESSION@|$SESSION|g" -e "s|@XSRF@|$XSRF|g" \
  -e "s|@ACCOUNT@|$ACCOUNT|g" -e "s|@SYMBOL@|$SYMBOL|g" -e "s|@PRICE@|$PRICE|g" -e "s|@ORDER@|$ORDER|g" \
  "$(dirname "$0")/plan.yaml" > "$OUT/plan.yaml"
chmod a+rw "$OUT"
# WSL에서 Windows의 Docker를 쓸 때는 DOCKER=docker.exe, WORKDIR에 Windows 경로를 넘긴다.
# ZAP 프록시는 기본 8080을 쓴다. 호스트 네트워크에서는 core와 겹치므로 8090으로 옮긴다.
"$DOCKER" run --rm ${DOCKER_NETWORK:+--network "$DOCKER_NETWORK"} --add-host=host.docker.internal:host-gateway \
  -v "${WORKDIR:-$(cd "$OUT" && pwd)}:/zap/wrk:rw" "$IMAGE" zap.sh -cmd -port 8090 -autorun /zap/wrk/plan.yaml
