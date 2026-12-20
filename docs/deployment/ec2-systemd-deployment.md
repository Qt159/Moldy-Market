# EC2 deployment preparation

This guide prepares an EC2 systemd service matching `deploy/moldy-market.service.example`, `application-prod.yaml`, and `notification-lambda/`. It does not provision AWS infrastructure directly.

## Requirements

- Ubuntu EC2 with Java 17+ (`pom.xml` targets Java 17) and Maven installed for on-host build, or transfer a CI-built JAR.
- An EC2 instance profile with least-privilege access to the required S3 bucket and SQS queue (when outbox is enabled). The backend uses the AWS SDK default credentials chain; avoid static AWS keys. DynamoDB is only needed by `notification-lambda`, not by the Spring Boot API process (in-app notifications read/write PostgreSQL `notifications`).
- Private RDS PostgreSQL 16 connectivity with CA trust configured for `sslmode=verify-full` (`DB_SSL_ROOT_CERT`).
- Redis 7 connectivity with SSL (`SPRING_DATA_REDIS_SSL_ENABLED=true`) for `app.rate-limit.store=redis`.
- `/etc/moldy-market/moldy.env` created outside Git with mode `0600` (`root:root` or service-readable protected permissions).
- Verified schema migrations (`deploy/sql/20261204..20261207-*.sql`) applied and validated per [the database migration plan](../production-database-migration-plan.md) before enabling `SPRING_PROFILES_ACTIVE=prod` (which sets `hibernate.ddl-auto=validate`).

## Build and stage the JAR

Install the local `shared` Maven module before packaging the backend:

```bash
cd /opt/src/moldy-market
git fetch origin
git checkout <merged-branch>
git pull --ff-only origin <merged-branch>
./mvnw -f shared/pom.xml clean install -DskipTests
./mvnw clean verify
sudo install -d -o ubuntu -g ubuntu -m 0750 /opt/moldy-market
sudo install -o ubuntu -g ubuntu -m 0640 target/moldyMarket-0.0.1-SNAPSHOT.jar /opt/moldy-market/app.jar
```

If deploying `notification-lambda` separately to AWS Lambda, build it after installing `shared`:

```bash
./mvnw -f notification-lambda/pom.xml clean package
```

## Create the environment file

```bash
sudo install -d -o root -g ubuntu -m 0750 /etc/moldy-market
sudoedit /etc/moldy-market/moldy.env
sudo chown root:root /etc/moldy-market/moldy.env
sudo chmod 0600 /etc/moldy-market/moldy.env
```

Required production environment groups (`application-prod.yaml` + `application.yaml`):
- **Database:** `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `DB_SSL_ROOT_CERT`
- **Redis:** `SPRING_DATA_REDIS_HOST`, `SPRING_DATA_REDIS_PORT` (default `6379`), `SPRING_DATA_REDIS_PASSWORD`, `SPRING_DATA_REDIS_SSL_ENABLED` (`true`)
- **Security & Proxy:** `JWT_SECRET`, `CORS_ALLOWED_ORIGINS` (exact HTTPS User & Admin origins), `TRUSTED_REVERSE_PROXY_REGEX`, `SECURITY_COOKIE_SAME_SITE` (`Lax` same-site or `None` cross-site), `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_FULL_NAME`
- **AWS & Email:** `AWS_REGION`, `AWS_S3_BUCKET_NAME`, `AWS_SQS_NOTIFICATION_QUEUE_URL`, `BREVO_API_KEY`, `BREVO_SENDER_EMAIL`, `BREVO_SENDER_NAME`, `MAIL_HOST`/`MAIL_PORT`/`MAIL_USERNAME`/`MAIL_PASSWORD`
- **SePay:** `SEPAY_BANK_ACCOUNT`, `SEPAY_BANK_NAME`, `SEPAY_WEBHOOK_SECRET_KEY`, `SEPAY_WEBHOOK_API_KEY`
- **Jobs / Features:** `NOTIFICATIONS_OUTBOX_ENABLED` (`true`/`false`), `STORAGE_CLEANUP_ENABLED` (`true`), `FEATURES_DISPUTES_ENABLED` (`true`)

## Install and start systemd unit

Review [deploy/moldy-market.service.example](../../deploy/moldy-market.service.example), then install:

```bash
sudo install -o root -g root -m 0644 deploy/moldy-market.service.example /etc/systemd/system/moldy-market.service
sudo systemctl daemon-reload
sudo systemctl enable --now moldy-market.service
sudo systemctl status --no-pager moldy-market.service
sudo journalctl -u moldy-market.service -n 100 --no-pager
```

Note: `systemd` runs as user `ubuntu`; ensure `/etc/moldy-market/moldy.env` is readable by `systemd` (`EnvironmentFile=` is read as root by PID 1 before dropping privileges to `ubuntu`). Never dump environment variables into logs or support output.

## Verify

```bash
sudo systemctl is-active moldy-market.service
curl --fail --silent --show-error http://127.0.0.1:8080/api/v1/categories
```

`/api/v1/categories` is a public `GET` endpoint. Production OpenAPI/Swagger (`/swagger-ui.html`, `/v3/api-docs`) is disabled (`springdoc.api-docs.enabled=false`).

## Operational notes

- Inspect logs via `journalctl -u moldy-market.service`.
- Keep `NOTIFICATIONS_OUTBOX_ENABLED=false` until the `notification_outbox` table, SQS queue, `notification-lambda` trigger, Brevo sender, and DLQ have been verified.
- Configure reverse proxy HTTPS/WSS (`Upgrade`/`Connection` headers for `/chat/**` SockJS), RDS CA certs, and CloudFront Security Headers separately.
