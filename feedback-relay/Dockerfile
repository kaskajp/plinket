FROM node:24-alpine AS node
FROM alpine:3.25
RUN apk upgrade --no-cache && apk add --no-cache libstdc++ && addgroup -g 1000 node && adduser -D -u 1000 -G node node
COPY --from=node /usr/local/bin/node /usr/local/bin/node
ENV NODE_ENV=production HOST=0.0.0.0
WORKDIR /app
COPY --chown=node:node package.json server.mjs github.mjs ./
USER node
EXPOSE 8080
CMD ["node", "server.mjs"]
