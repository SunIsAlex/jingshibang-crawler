export interface ParsedPaperMetadata {
  year: number | null;
  minYear: number | null;
  maxYear: number | null;
  region: string | null;
  grade: string | null;
  subject: string | null;
  semester: string | null;
  examType: string | null;
  isCompilation: boolean;
}

const BEIJING_DISTRICTS = [
  "海淀",
  "西城",
  "东城",
  "朝阳",
  "丰台",
  "石景山",
  "通州",
  "顺义",
  "昌平",
  "大兴",
  "房山",
  "门头沟",
  "怀柔",
  "平谷",
  "密云",
  "延庆",
] as const;

const PROVINCES = [
  "天津",
  "上海",
  "重庆",
  "山东",
  "江苏",
  "浙江",
  "广东",
  "湖北",
  "湖南",
  "四川",
  "贵州",
  "云南",
  "河北",
  "河南",
  "安徽",
  "福建",
  "广西",
  "海南",
  "江西",
  "甘肃",
  "辽宁",
  "吉林",
  "黑龙江",
  "陕西",
  "山西",
  "青海",
  "宁夏",
  "内蒙古",
] as const;

const GRADES = [
  "高三",
  "高二",
  "高一",
  "初三",
  "初二",
  "初一",
  "六年级",
  "五年级",
  "四年级",
  "三年级",
  "二年级",
  "一年级",
] as const;

const SUBJECTS = [
  "道德与法治",
  "语文",
  "数学",
  "英语",
  "物理",
  "化学",
  "生物",
  "政治",
  "历史",
  "地理",
] as const;

const EXAM_TYPE_RULES: Array<{ type: string; pattern: RegExp }> = [
  { type: "汇编", pattern: /汇编|章节综合/u },
  { type: "高考真题", pattern: /高考真题|高考/u },
  { type: "一模", pattern: /一模/u },
  { type: "二模", pattern: /二模/u },
  { type: "三模", pattern: /三模/u },
  { type: "零模", pattern: /零模/u },
  { type: "期末", pattern: /期末/u },
  { type: "期中", pattern: /期中/u },
  { type: "月考", pattern: /月考/u },
  { type: "统练", pattern: /统练/u },
  { type: "阶段检测", pattern: /阶段检测/u },
  { type: "开学考", pattern: /开学考/u },
  { type: "练习", pattern: /练习/u },
  { type: "查漏补缺", pattern: /查漏补缺/u },
];

export function parsePaperMetadata(title: string): ParsedPaperMetadata {
  const yearMatches = [...title.matchAll(/(?<!\d)(20\d{2})(?!\d)/g)].map((m) => Number(m[1]));
  const minYear = yearMatches.length > 0 ? Math.min(...yearMatches) : null;
  const maxYear = yearMatches.length > 0 ? Math.max(...yearMatches) : null;
  const year = maxYear;

  let region: string | null = null;
  for (const district of BEIJING_DISTRICTS) {
    if (title.includes(district)) {
      region = district;
      break;
    }
  }
  if (!region && title.includes("北京")) region = "北京";
  if (!region && title.includes("全国")) region = "全国";
  if (!region) {
    for (const province of PROVINCES) {
      if (title.includes(province)) {
        region = province;
        break;
      }
    }
  }

  let grade: string | null = null;
  for (const candidate of GRADES) {
    if (title.includes(candidate)) {
      grade = candidate;
      break;
    }
  }
  if (!grade && /高考/.test(title)) grade = "高三";

  let subject: string | null = null;
  for (const candidate of SUBJECTS) {
    if (title.includes(candidate)) {
      subject = candidate;
      break;
    }
  }

  let semester: string | null = null;
  if (/(?:（上）|\(上\)|上期中|上期末|高[一二三]上|初[一二三]上)/u.test(title)) {
    semester = "上";
  } else if (/(?:（下）|\(下\)|下期中|下期末|高[一二三]下|初[一二三]下)/u.test(title)) {
    semester = "下";
  }

  let examType: string | null = null;
  for (const rule of EXAM_TYPE_RULES) {
    if (rule.pattern.test(title)) {
      examType = rule.type;
      break;
    }
  }

  const isCompilation = /汇编|章节综合/u.test(title);

  return {
    year,
    minYear,
    maxYear,
    region,
    grade,
    subject,
    semester,
    examType,
    isCompilation,
  };
}
