#!/bin/bash
# 由 MySQL 官方镜像的初始化流程 source 执行（仅在数据目录为空、首次启动时运行）。
# 两家银行使用同一套账户表结构，各自导入不同的初始数据。
set -e
SCHEMA_DIR=/docker-entrypoint-initdb.d/schema

for db in bank_a bank_b; do
  echo "init account schema for ${db}"
  docker_process_sql --database="${db}" < "${SCHEMA_DIR}/account-schema.sql"
done
docker_process_sql --database=bank_a < "${SCHEMA_DIR}/seed-bank-a.sql"
docker_process_sql --database=bank_b < "${SCHEMA_DIR}/seed-bank-b.sql"

echo "init transfer schema"
docker_process_sql --database=ctb_transfer < "${SCHEMA_DIR}/transfer-schema.sql"
