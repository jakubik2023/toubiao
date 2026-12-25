#!/bin/sh
set -eu

# Optional extra CA certificates for outbound HTTPS (LLM APIs, webhooks, ...).
# Mount PEM files into /app/extra-certs (or APP_EXTRA_CA_DIR) and they are added
# to a private copy of the JDK trust store on every container start.
CERT_DIR="${APP_EXTRA_CA_DIR:-/app/extra-certs}"
if [ -d "$CERT_DIR" ]; then
  truststore="/tmp/aitoubiao-cacerts"
  copied=0
  for cert in "$CERT_DIR"/*.pem "$CERT_DIR"/*.crt "$CERT_DIR"/*.cer; do
    [ -f "$cert" ] || continue
    if [ "$copied" = "0" ]; then
      cp "${JAVA_HOME}/lib/security/cacerts" "$truststore"
      copied=1
    fi
    alias="extra-$(basename "$cert" | tr -c 'A-Za-z0-9_.-' '_' | cut -c1-50)"
    echo "Trusting extra CA certificate: $cert (alias: $alias)"
    keytool -importcert -trustcacerts -noprompt -alias "$alias" -file "$cert" -keystore "$truststore" -storepass changeit >/dev/null
  done
  if [ "$copied" = "1" ]; then
    export JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=$truststore -Djavax.net.ssl.trustStorePassword=changeit ${JAVA_TOOL_OPTIONS:-}"
  fi
fi

exec java -jar /app/app.jar
