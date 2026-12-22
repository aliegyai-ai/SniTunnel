# 2.99.49 (problems.md #97): «نفق جوجل» — Xray (VLESS · WebSocket) على Google Cloud Run.
# بيتبني على Cloud Build من deploy.sh. نفس نسخة Xray بتاعة التطبيق، من المصدر الرسمي.
FROM golang:1-alpine AS build
ARG XRAY_VER=v26.11.9
RUN apk add --no-cache git && git clone -q --depth 1 --branch "$XRAY_VER" https://github.com/XTLS/Xray-core /src
WORKDIR /src
RUN CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -buildid= -checklinkname=0" -o /xray ./main

FROM alpine:3
RUN adduser -D -H -u 10001 xray
COPY --from=build /xray /usr/local/bin/xray
COPY entrypoint.sh /entrypoint.sh
USER 10001
ENTRYPOINT ["/bin/sh", "/entrypoint.sh"]
