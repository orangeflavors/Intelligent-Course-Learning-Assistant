export interface CourseSuggestion {
  label: string
  question: string
}

const byKeyword: Array<{ test: RegExp; items: CourseSuggestion[] }> = [
  {
    test: /数据结构|算法/,
    items: [
      { label: '排序与复杂度', question: '快速排序的时间复杂度是多少？' },
      { label: '线性结构', question: '栈和队列有什么区别？' },
      { label: '树结构', question: '二叉搜索树的查找过程是怎样的？' },
      { label: '图', question: '广度优先搜索和深度优先搜索有什么区别？' },
    ],
  },
  {
    test: /操作系统/,
    items: [
      { label: '进程与线程', question: '进程和线程有什么区别？' },
      { label: '死锁', question: '死锁产生的四个必要条件是什么？' },
      { label: '调度', question: '常见的处理机调度算法有哪些？' },
      { label: '内存', question: '什么是虚拟内存？' },
    ],
  },
  {
    test: /计算机网络|网络/,
    items: [
      { label: '传输层', question: 'TCP 为什么需要三次握手？' },
      { label: '应用层', question: 'DNS 域名解析的过程是什么？' },
      { label: '协议对比', question: 'TCP 和 UDP 有什么区别？' },
      { label: 'HTTP', question: 'HTTP 请求报文由哪些部分组成？' },
    ],
  },
  {
    test: /数据库/,
    items: [
      { label: '事务', question: '事务的 ACID 特性分别是什么？' },
      { label: '范式', question: '数据库的三大范式是什么？' },
      { label: '索引', question: '数据库索引为什么能加快查询？' },
      { label: '成绩计算', question: '实验 85 分、作业 90 分、期末 88 分，总评是多少？' },
    ],
  },
  {
    test: /软件工程/,
    items: [
      { label: '测试', question: '黑盒测试和白盒测试有什么区别？' },
      { label: '设计原则', question: '什么是高内聚与低耦合？' },
      { label: '需求工程', question: '需求分析阶段的主要任务是什么？' },
      { label: '考核', question: '软件工程课程的总评成绩怎么计算？' },
    ],
  },
  {
    test: /数学|高数|微积分|线性代数/,
    items: [
      { label: '导数', question: '如何理解导数的几何意义？' },
      { label: '极限', question: '什么是洛必达法则？' },
      { label: '积分', question: '定积分和不定积分有什么区别？' },
      { label: '级数', question: '如何判断正项级数的收敛性？' },
    ],
  },
  {
    test: /人工智能|机器学习|智能/,
    items: [
      { label: '基本概念', question: '什么是机器学习？' },
      { label: '监督学习', question: '监督学习和无监督学习有什么区别？' },
      { label: '模型评估', question: '如何评估一个分类模型的效果？' },
      { label: '神经网络', question: '神经网络中的激活函数有什么作用？' },
    ],
  },
]

const defaults: CourseSuggestion[] = [
  { label: '核心概念', question: '这门课程的核心概念有哪些？' },
  { label: '重点梳理', question: '请结合课程资料梳理本章的重点内容。' },
  { label: '概念辨析', question: '课程中容易混淆的概念有什么区别？' },
  { label: '复习建议', question: '根据课程资料，复习时应该重点关注什么？' },
]

export function suggestionsForCourse(courseName?: string | null): CourseSuggestion[] {
  const name = courseName || ''
  for (const group of byKeyword) {
    if (group.test.test(name)) return group.items
  }
  return defaults
}
