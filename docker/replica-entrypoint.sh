#!/bin/bash
# Read replica: copies the primary once (pg_basebackup), then follows its WAL stream.
set -e
PGDATA=/var/lib/postgresql/data/pgdata

if [ ! -s "$PGDATA/PG_VERSION" ]; then
  until pg_basebackup -d "host=postgres user=replicator password=replicator" \
        -D "$PGDATA" -R -X stream -c fast; do
    echo "primary is not ready, retrying in 2 s"
    rm -rf "$PGDATA"
    sleep 2
  done
fi
chmod 700 "$PGDATA"

exec postgres -D "$PGDATA" \
  -c hot_standby=on \
  -c hot_standby_feedback=on \
  -c shared_buffers=256MB \
  -c effective_cache_size=768MB \
  -c work_mem=8MB \
  -c random_page_cost=1.1
