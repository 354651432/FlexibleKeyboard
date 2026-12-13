# -*- coding: utf-8 -*-
"""把 wiki_dict 全量词条裁剪成一份适合手机输入法的专名词库。

裁剪策略（保证启动解析耗时可控）：
  1. 长度只保留 2-4 字；
  2. 3-4 字的条目，首字必须是百家姓里的姓（复姓整串匹配），这样留下的是人名/專名；
  3. 2 字条目全留（多是「量子」「函数」这类术语，体积不大）；
  4. 其余（5-6 字、非姓氏开头的长条目）丢掉。
"""
import gzip
import os
import sys
from collections import Counter

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, 'app', 'src', 'main', 'res', 'raw', 'wiki_dict.gz')
OUT = os.path.join(ROOT, 'app', 'src', 'main', 'res', 'raw', 'wiki_names.gz')

SURNAMES = set(
    '赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏水窦章云苏潘葛奚范彭郎鲁韦昌马苗凤花方俞任袁柳'
    '鲍史唐费廉岑薛雷贺倪汤滕殷罗毕郝邬安常乐于时傅皮卞齐康伍余元卜顾孟平黄和穆萧尹姚邵湛汪祁毛禹狄米贝明臧计伏成戴谈宋茅庞'
    '熊纪舒屈项祝董梁杜阮蓝闵席季麻强贾路娄危江童颜郭梅盛林刁钟徐邱骆高夏蔡田樊胡凌霍虞万支柯昝管卢莫经房裘缪干解应宗丁宣'
    '贲邓郁单杭洪包诸左石崔吉钮龚程嵇邢滑裴陆荣翁荀羊於惠甄麴家封芮羿储靳汲邴糜松井段富巫乌焦巴弓牧隗山谷车侯宓蓬全郗班仰秋'
    '仲伊宫宁仇栾甘厉戎祖武符刘景詹束龙叶幸司韶郜黎蓟薄印宿白怀蒲邰从鄂索咸籍赖卓蔺屠蒙池乔阴鬱胥能苍双闻莘党翟谭贡劳逄姬申'
    '扶堵冉宰郦雍卻璩桑桂濮牛寿通边扈燕冀郏浦尚农温别庄晏柴瞿阎充慕连茹习宦艾鱼容向古易慎戈廖庾终暨居衡步都耿满弘匡国文寇广'
    '禄阙东欧殳沃利蔚越夔隆师巩厍聂晁勾敖融冷訾辛阚那简饶空曾毋沙乜养鞠须丰巢关蒯相查后荆红游竺权逮盍益桓公'
)
COMPOUND = ('欧阳', '太史', '端木', '上官', '司马', '东方', '独孤', '南宫', '万俟', '闻人',
            '夏侯', '诸葛', '尉迟', '公羊', '赫连', '澹台', '皇甫', '宗政', '濮阳', '公冶',
            '太叔', '申屠', '公孙', '慕容', '仲孙', '钟离', '长孙', '宇文', '司徒', '鲜于',
            '司空', '闾丘', '子车', '亓官', '司寇', '巫马', '公西', '颛孙', '壤驷', '公良',
            '漆雕', '乐正', '宰父', '谷梁', '拓跋', '夹谷', '轩辕', '令狐', '段干', '百里',
            '呼延', '东郭', '南门', '羊舌', '微生', '梁丘', '左丘', '东门', '西门', '南宫')


def starts_with_surname(w):
    if w[:2] in COMPOUND:
        return True
    return w[0] in SURNAMES


def main():
    stat = Counter()
    keep = []
    with gzip.open(SRC, 'rt', encoding='utf-8') as f:
        for line in f:
            line = line.rstrip('\n')
            if not line:
                continue
            word = line.split('\t')[0]
            n = len(word)
            stat['len%d' % n] += 1
            if n == 2:
                keep.append(line)
                stat['keep_2'] += 1
            elif n in (3, 4) and starts_with_surname(word):
                keep.append(line)
                stat['keep_%d_surname' % n] += 1
            else:
                stat['drop'] += 1

    with gzip.open(OUT, 'wt', encoding='utf-8', compresslevel=9) as g:
        g.write('\n'.join(keep))
        g.write('\n')

    report = ['统计: ' + ', '.join('%s=%d' % (k, v) for k, v in sorted(stat.items())),
              '保留 %d 条，文件 %.2f MB' % (len(keep), os.path.getsize(OUT) / 1024.0 / 1024.0)]
    open(os.path.join(HERE, 'wiki_trim_report.txt'), 'w', encoding='utf-8').write('\n'.join(report))
    print('\n'.join(report))


if __name__ == '__main__':
    main()