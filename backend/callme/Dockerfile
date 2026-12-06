FROM node:22-bookworm-slim
WORKDIR /app
ENV NODE_ENV=production
COPY package.json package-lock.json ./
RUN npm ci --omit=dev && npm cache clean --force
COPY --chown=node:node src ./src
COPY --chown=node:node scripts ./scripts
COPY --chown=node:node migrations ./migrations
COPY --chown=node:node legacy ./legacy
RUN node scripts/legacy-exports.js && mkdir -p /data/storage /run/callme && chown node:node /data/storage
USER node
CMD ["node", "src/server.js"]
