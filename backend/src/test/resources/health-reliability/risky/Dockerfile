FROM node:20
HEALTHCHECK --interval=5s --timeout=30s --retries=0 CMD curl -f http://localhost/health || exit 1
CMD ["node", "server.js"]
