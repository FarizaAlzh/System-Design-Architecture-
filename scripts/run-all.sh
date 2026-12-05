#!/usr/bin/env bash
# Runs the SIS #4 steps in order. Stop on the first error and read the output.
set -e
cd "$(dirname "$0")/.."

# 1. Databases, Redis, Kafka
docker compose up -d
sleep 60

# 2. Kafka topics (3 partitions copies, min.insync.replicas=2)
docker compose exec -T kafka-1 /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka-1:9092 \
  --create --if-not-exists --topic score-updates --partitions 12 --replication-factor 3 \
  --config min.insync.replicas=2
docker compose exec -T kafka-1 /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka-1:9092 \
  --create --if-not-exists --topic score-updates.DLT --partitions 12 --replication-factor 3 \
  --config min.insync.replicas=2

# 3. SQL for the async consumer (safe to run twice)
docker compose exec -T postgres psql -U lb -d leaderboard < sql/05_async.sql

# 4. Image and Kubernetes cluster
docker build -t leaderboard:1.0 .
kind create cluster --name kind --config k8s/kind-config.yaml || true
kind load docker-image leaderboard:1.0 --name kind
kubectl apply -f k8s/deployment.yaml -f k8s/service.yaml -f k8s/hpa.yaml
kubectl rollout status deployment/leaderboard --timeout=180s

echo "Cluster is ready. Now run the load tests from docs/sis4/REPORT.md"
