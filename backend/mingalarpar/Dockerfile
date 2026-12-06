FROM node:22-bookworm-slim@sha256:5ec23b7c622b00547753bc6ffd78085dd868a68aeb41c8e0a1418f033e13d96d
WORKDIR /app
ENV NODE_ENV=production
COPY package.json package-lock.json ./
# Firestore is not part of this backend; omit its optional dependency tree.
# Linux x64 Argon2 is explicitly pinned for this deployment target.
RUN npm ci --omit=dev --omit=optional && npm cache clean --force && chown -R node:node /app
COPY --chown=node:node src ./src
COPY --chown=node:node scripts ./scripts
COPY --chown=node:node migrations ./migrations
COPY --chown=node:node legacy ./legacy
COPY --chown=node:node schema ./schema
# Test fixtures/control routes are never shipped to deployed API images.
RUN mkdir -p /data/storage /run/mingalarpar && chown node:node /data/storage
USER node
RUN node scripts/legacy-exports.js
CMD ["node", "src/server.js"]
