// Usage: node tools/convert.js schedule-data.js app/src/main/assets/schedule.json
const fs = require('fs'), vm = require('vm');
const ctx = {}; vm.createContext(ctx);
vm.runInContext(fs.readFileSync(process.argv[2], 'utf8') + ';this.OUT={1:SEM1_DATA,2:SEM2_DATA};', ctx);
fs.writeFileSync(process.argv[3], JSON.stringify(ctx.OUT));
