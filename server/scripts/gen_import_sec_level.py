# -*- coding: utf-8 -*-
"""从 数据治理.xlsx 生成 sec_table_level 一次性导入 SQL（一次性工具，非业务代码）"""
import json

rows = json.load(open(r'E:\工作文档\_sec_merged.json', encoding='utf-8'))

def esc(s):
    if s is None:
        return 'NULL'
    t = str(s).replace('\\', '\\\\').replace("'", "''").replace('\n', ' ').replace('\r', '')
    return "'" + t + "'"

lines = []
lines.append('-- ' + '=' * 69)
lines.append('-- 敏感表分级一次性导入脚本（来源：数据治理.xlsx，2026-11-24 导出）')
lines.append('-- 原始 205 行按 (db_name, table_name) 去重为 141 个唯一表；等级跨实例一致已核实（零冲突）。')
lines.append('-- ds_id 全部为 NULL：xlsx 覆盖的 11 个 host:db 组合均未在平台纳管，')
lines.append('-- 待数据源纳管后按 db_name 回填：UPDATE sec_table_level SET ds_id=? WHERE db_name=? AND ds_id IS NULL;')
lines.append('-- 适用范围：center_name=信息管理中心，dept_code 预留为空。')
lines.append('-- ' + '=' * 69)
lines.append('')
lines.append('INSERT INTO `sec_table_level`')
lines.append('  (`ds_id`, `db_name`, `table_name`, `table_comment`, `system_name`,')
lines.append('   `security_level`, `has_personal_info`, `has_sensitive_info`, `has_trade_secret`,')
lines.append('   `center_name`, `dept_code`, `ops_level`, `ops_impact`, `ops_recover`, `status`) VALUES')

vals = []
for m in sorted(rows, key=lambda x: (x['db'], x['table'])):
    v = ('  (NULL, %s, %s, %s, %s, %s, %s, %s, %s, %s, NULL, %s, %s, %s, %s)' %
         (esc(m['db']), esc(m['table'].lower()), esc(m['comment']), esc(m['system']),
          esc(m['sec']), esc(m['pi']), esc(m['si']), esc(m['ts']),
          esc('信息管理中心'), esc(m['ops']), esc(m['impact']), esc(m['recover']), esc('ACTIVE')))
    vals.append(v)

lines.append(',\n'.join(vals) + ';')

out = '\n'.join(lines)
open(r'E:\AI-projects\open-info-center\open-info-center\server\scripts\import_sec_level.sql',
     'w', encoding='utf-8').write(out)
print('rows:', len(vals))
