FROM node:22-bookworm-slim
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --omit=dev --ignore-scripts --no-audit --no-fund && npm cache clean --force
COPY scripts/config.js scripts/epg-merge.js scripts/home-quality.js scripts/official-blocklist.js ./scripts/
COPY scripts/parse-playlist.js scripts/playlist.js scripts/refresh-guide.js scripts/regions.js ./scripts/
COPY scripts/remote-check.js scripts/sources.js scripts/update.js scripts/validate.js scripts/xmltv.js ./scripts/
COPY config/example.json ./config/
COPY examples/channels.m3u examples/local.txt examples/guide.xml ./examples/
COPY deploy/content/entry.js ./deploy/content/
USER 10001:10001
ENTRYPOINT ["node", "--max-old-space-size=384", "--max-semi-space-size=8", "/app/deploy/content/entry.js"]
CMD ["sample"]
