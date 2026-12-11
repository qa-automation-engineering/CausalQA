import {build} from 'esbuild';
await build({entryPoints:['src/main.tsx'],bundle:true,minify:true,legalComments:'eof',target:'es2022',outfile:'../causalqa-server/src/main/resources/web/app.js',define:{'process.env.NODE_ENV':'"production"'}});
