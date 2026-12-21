# Wasteland Intel + NCR tolls mock — лёгкий Node.js-сервис без npm-зависимостей.
# Образ: только stdlib Node 22 + server.js + public/ + mappings/ (npm install не нужен).
FROM node:22-alpine

ENV NODE_ENV=production \
    PORT=8080 \
    HOST=0.0.0.0 \
    MOCK_STATE_FILE=/app/.state/state.json

WORKDIR /app

COPY server.js package.json ./
COPY public ./public
COPY mappings ./mappings

# Каталог для файла состояния (переживает `docker restart`, но не пересоздание контейнера).
RUN mkdir -p /app/.state && chown -R node:node /app
USER node

EXPOSE 8080

HEALTHCHECK --interval=5s --timeout=3s --start-period=3s --retries=12 \
  CMD wget -q -O - http://127.0.0.1:8080/health > /dev/null || exit 1

CMD ["node", "server.js"]
