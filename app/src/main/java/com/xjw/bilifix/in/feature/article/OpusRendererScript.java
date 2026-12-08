package com.xjw.bilifix.in.feature.article;

import static com.xjw.bilifix.in.core.ModuleConstants.PROJECT_NEW_ISSUE_URL;

import org.json.JSONObject;

public final class OpusRendererScript {
    private OpusRendererScript() {
    }

    public static String source(boolean imagePreviewEnabled, String articleUrl) {
        return """
                (() => {
                  try {
                    const imagePreviewEnabled = __BILIFIX_IMAGE_PREVIEW_ENABLED__;
                    const articleUrl = __BILIFIX_ARTICLE_URL__;
                    const issueUrl = __BILIFIX_ISSUE_URL__;
                    const state = window.__INITIAL_STATE__;
                    const info = state && state.readInfo;
                    const opus = info && info.opus;
                    const paragraphs = opus && opus.content && opus.content.paragraphs;
                    const root = document.querySelector('.eva3-content');
                    if (!root) return 'bilifix:no-root';
                    if (!Array.isArray(paragraphs) || paragraphs.length === 0) {
                      return 'bilifix:no-opus-data';
                    }
                    // Keyed by article URL: a recycled WebView carrying another article's
                    // marker must still re-render instead of showing the previous content.
                    if (root.dataset.bilifixRendered === articleUrl) {
                      return 'bilifix:already-rendered';
                    }

                    let style = document.getElementById('bilifix-opus-style');
                    if (!style) {
                      style = document.createElement('style');
                      style.id = 'bilifix-opus-style';
                      style.textContent = `
                        .bilifix-opus-reader{box-sizing:border-box;padding:8px 18px 28px;color:#2f3238;font-size:16px;line-height:1.75;word-break:break-word;overflow-wrap:anywhere}
                        .night-mode .bilifix-opus-reader{color:#d0d3d7}
                        .bilifix-opus-paragraph{margin:0 0 12px;min-height:8px;white-space:pre-wrap}
                        .bilifix-opus-quote{margin:4px 0 14px;padding:6px 10px;border-left:4px solid #c9ccd0;background:rgba(128,128,128,.10)}
                        .bilifix-opus-quote .bilifix-opus-paragraph{margin:0}
                        .bilifix-opus-heading{margin:20px 0 10px;font-size:20px;line-height:1.45;font-weight:700;white-space:pre-line}
                        .bilifix-opus-image{display:block;width:100%;height:auto;margin:8px 0 14px;border-radius:4px;background:rgba(128,128,128,.08)}
                        .bilifix-opus-image.bilifix-previewable{cursor:pointer;-webkit-tap-highlight-color:transparent;touch-action:manipulation}
                        .bilifix-opus-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:6px;margin:8px 0 14px}
                        .bilifix-opus-grid .bilifix-opus-image{height:160px;margin:0;object-fit:cover}
                        .bilifix-opus-line{display:block;max-width:100%;margin:18px auto}
                        .bilifix-opus-list{margin:0 0 14px;padding-left:24px}
                        .bilifix-opus-list li{margin:4px 0}
                        .bilifix-opus-card{display:flex;flex-direction:column;gap:3px;margin:8px 0 14px;padding:10px 12px;border-radius:6px;background:rgba(128,128,128,.10);color:inherit;text-decoration:none}
                        .bilifix-opus-card-title{font-weight:600;line-height:1.4}
                        .bilifix-opus-card-desc{font-size:13px;line-height:1.4;color:#9499a0}
                        .bilifix-opus-code{box-sizing:border-box;margin:8px 0 14px;padding:12px;overflow:auto;border-radius:6px;background:rgba(128,128,128,.12);font:13px/1.55 monospace;white-space:pre-wrap}
                        .bilifix-opus-link{color:#00aeec;text-decoration:none}
                        .bilifix-opus-divider{border:0;border-top:1px solid rgba(128,128,128,.28);margin:18px 0}
                        .bilifix-opus-meta{display:flex;align-items:center;justify-content:space-between;gap:12px;margin:28px 0 0;color:#9499a0;font-size:12px;line-height:1.6}
                        .bilifix-opus-meta-left{display:flex;align-items:center;gap:14px;min-width:0;white-space:nowrap}
                        .bilifix-opus-meta-right{min-width:0;text-align:right}
                        .night-mode .bilifix-opus-meta{color:#8b8f96}
                        .bilifix-opus-footer{margin:20px 0 0;color:#9499a0;font-size:12px;line-height:1.6;text-align:right}
                        .night-mode .bilifix-opus-footer{color:#8b8f96}
                        .bilifix-opus-feedback{color:inherit;text-decoration:underline;text-underline-offset:2px;-webkit-tap-highlight-color:transparent}
                      `;
                      document.head.appendChild(style);
                    }

                    const dark = document.documentElement.classList.contains('night-mode');
                    const make = (tag, className) => {
                      const element = document.createElement(tag);
                      if (className) element.className = className;
                      return element;
                    };
                    const validColor = value => typeof value === 'string'
                      && /^#[0-9a-f]{6}$/i.test(value);
                    const safeUrl = value => typeof value === 'string'
                      && /^((https?|bilibili):)?[/][/]/i.test(value) ? value : '';
                    const applyTextStyle = (element, source) => {
                      const styleData = source && source.style || {};
                      if (styleData.bold) element.style.fontWeight = '700';
                      if (styleData.italic) element.style.fontStyle = 'italic';
                      if (styleData.strikethrough) element.style.textDecoration = 'line-through';
                      const color = dark ? source && source.dark_color : source && source.color;
                      if (validColor(color)) element.style.color = color;
                      const size = Number(source && source.font_size);
                      if (size > 0 && size <= 40) element.style.fontSize = `${size}px`;
                    };
                    const appendNodes = (parent, nodes) => {
                      (Array.isArray(nodes) ? nodes : []).forEach(node => {
                        if (!node) return;
                        if (node.word) {
                          const span = make('span');
                          span.textContent = node.word.words || '';
                          applyTextStyle(span, node.word);
                          parent.appendChild(span);
                        } else if (node.link) {
                          const href = safeUrl(node.link.link);
                          const span = make(href ? 'a' : 'span', href ? 'bilifix-opus-link' : '');
                          span.textContent = node.link.show_text || '';
                          applyTextStyle(span, node.link);
                          if (href) span.href = href;
                          parent.appendChild(span);
                        } else if (node.emote) {
                          parent.appendChild(document.createTextNode(node.emote.raw_text || ''));
                        } else if (node.formula) {
                          parent.appendChild(
                            document.createTextNode(node.formula.latex_content || ''));
                        }
                      });
                    };
                    const gallery = [];
                    const openGallery = (event, galleryIndex) => {
                      event.preventDefault();
                      event.stopPropagation();
                      const bridge = window.BiliFixBridge;
                      if (!bridge || typeof bridge.openImages !== 'function') return;
                      try {
                        bridge.openImages(JSON.stringify(gallery), galleryIndex);
                      } catch (error) {
                        console.error('[BiliFix] image preview failed', error);
                      }
                    };
                    const appendPictures = (parent, pictures) => {
                      const usable = pictures.filter(pic => pic && pic.url);
                      if (!usable.length) return;
                      const holder = usable.length > 1
                        ? make('div', 'bilifix-opus-grid') : parent;
                      usable.forEach(pic => {
                        const image = make('img', 'bilifix-opus-image');
                        const url = String(pic.url).replace(/^http:/, 'https:');
                        const galleryIndex = gallery.length;
                        gallery.push({
                          url,
                          width: Math.max(0, Number(pic.width) || 0),
                          height: Math.max(0, Number(pic.height) || 0)
                        });
                        image.src = url;
                        image.alt = '';
                        image.loading = 'lazy';
                        image.dataset.bilifixGalleryIndex = String(galleryIndex);
                        if (imagePreviewEnabled) {
                          image.classList.add('bilifix-previewable');
                          image.setAttribute('role', 'button');
                          image.tabIndex = 0;
                          image.addEventListener('click', event => {
                            openGallery(event, galleryIndex);
                          });
                          image.addEventListener('keydown', event => {
                            if (event.key === 'Enter' || event.key === ' ') {
                              openGallery(event, galleryIndex);
                            }
                          });
                        }
                        holder.appendChild(image);
                      });
                      if (holder !== parent) parent.appendChild(holder);
                    };
                    const appendCard = (parent, linkCard) => {
                      const card = linkCard && linkCard.card;
                      if (!card) return;
                      const href = safeUrl(card.link);
                      const anchor = make(href ? 'a' : 'div', 'bilifix-opus-card');
                      if (href) anchor.href = href;
                      const title = make('span', 'bilifix-opus-card-title');
                      title.textContent = card.show_text || linkCard.default_text || '相关内容';
                      anchor.appendChild(title);
                      if (card.show_text && linkCard.default_text) {
                        const label = make('span', 'bilifix-opus-card-desc');
                        label.textContent = linkCard.default_text;
                        anchor.appendChild(label);
                      }
                      parent.appendChild(anchor);
                    };
                    const appendBlock = (parent, tag, className, format, nodes) => {
                      const block = make(tag, className);
                      if (format.align === 1) block.style.textAlign = 'center';
                      if (format.align === 2) block.style.textAlign = 'right';
                      if (format.indent && format.indent.first_line_indent) {
                        block.style.textIndent = '2em';
                      }
                      appendNodes(block, nodes);
                      parent.appendChild(block);
                      return block;
                    };
                    // Quote lines and list items come one per paragraph and a shared combine_hash
                    // joins a run; text paragraphs carrying a list's hash continue its last item.
                    let group = null;
                    const appendParagraph = (parent, paragraph) => {
                      if (!paragraph) return;
                      const type = Number(paragraph.para_type);
                      const format = paragraph.format || {};
                      const hash = format.combine_hash || '';
                      const nodes = paragraph.text && paragraph.text.nodes;
                      if (type === 4 || type === 5 || type === 6) {
                        if (!group || group.type !== type || group.hash !== hash) {
                          group = {
                            type,
                            hash,
                            element: make(type === 4 ? 'blockquote' : type === 5 ? 'ol' : 'ul',
                              type === 4 ? 'bilifix-opus-quote' : 'bilifix-opus-list')
                          };
                          parent.appendChild(group.element);
                        }
                        if (type === 4) {
                          appendBlock(group.element, 'div', 'bilifix-opus-paragraph', format, nodes);
                          return;
                        }
                        const listFormat = format.list_format || {};
                        group.item = appendBlock(group.element, 'li', '', format, nodes);
                        if (type === 5 && listFormat.order > 0) group.item.value = listFormat.order;
                        if (listFormat.level > 1) {
                          group.item.style.marginLeft = `${(listFormat.level - 1) * 1.5}em`;
                        }
                        return;
                      }
                      if (type === 1 && hash && group && group.item && group.hash === hash) {
                        appendBlock(group.item, 'div', 'bilifix-opus-paragraph', format, nodes);
                        return;
                      }
                      group = null;
                      if (type === 2) {
                        appendPictures(parent, paragraph.pic && paragraph.pic.pics || []);
                      } else if (type === 3) {
                        const pic = paragraph.line && paragraph.line.pic;
                        if (pic && pic.url) {
                          const image = make('img', 'bilifix-opus-line');
                          image.src = String(pic.url).replace(/^http:/, 'https:');
                          image.alt = '';
                          parent.appendChild(image);
                        } else {
                          parent.appendChild(make('hr', 'bilifix-opus-divider'));
                        }
                      } else if (type === 7) {
                        appendCard(parent, paragraph.link_card);
                      } else if (type === 8 && paragraph.code) {
                        const code = make('pre', 'bilifix-opus-code');
                        code.textContent = paragraph.code.content || '';
                        parent.appendChild(code);
                      } else if (paragraph.text) {
                        appendBlock(parent, type === 9 ? 'h2' : 'div',
                          type === 9 ? 'bilifix-opus-heading' : 'bilifix-opus-paragraph',
                          format, nodes);
                      }
                    };

                    const reader = make('article', 'bilifix-opus-reader');
                    const cover = opus.article && Array.isArray(opus.article.cover)
                      ? opus.article.cover[0] : null;
                    if (cover && cover.url) appendPictures(reader, [cover]);
                    paragraphs.forEach(paragraph => appendParagraph(reader, paragraph));
                    const formatViewCount = value => {
                      const count = Math.max(0, Number(value) || 0);
                      if (count < 10000) return String(Math.floor(count));
                      const wan = Math.floor(count / 1000) / 10;
                      return `${wan.toFixed(wan % 1 === 0 ? 0 : 1)}万`;
                    };
                    const articleId = Math.max(0, Number(info.id) || 0);
                    const viewCount = info.stats && Number(info.stats.view);
                    if (articleId > 0 || Number.isFinite(viewCount)) {
                      const meta = make('div', 'bilifix-opus-meta');
                      const metaLeft = make('span', 'bilifix-opus-meta-left');
                      if (Number.isFinite(viewCount)) {
                        const views = make('span');
                        views.textContent = `${formatViewCount(viewCount)}浏览`;
                        metaLeft.appendChild(views);
                      }
                      if (articleId > 0) {
                        const cvid = make('span');
                        cvid.textContent = `cv${articleId}`;
                        metaLeft.appendChild(cvid);
                      }
                      meta.appendChild(metaLeft);
                      let authority = '';
                      if (Number(info.reprint) === 0 && Number(info.type) !== 2) {
                        authority = '本文禁止转载或摘编';
                      } else if (Number(info.original) === 1 && Number(info.type) !== 2) {
                        authority = '本文为我原创';
                      }
                      if (authority) {
                        const metaRight = make('span', 'bilifix-opus-meta-right');
                        metaRight.textContent = authority;
                        meta.appendChild(metaRight);
                      }
                      reader.appendChild(meta);
                    }
                    const footer = make('footer', 'bilifix-opus-footer');
                    footer.appendChild(document.createTextNode('本专栏由BiliFix修复与渲染'));
                    footer.appendChild(make('br'));
                    footer.appendChild(document.createTextNode('排版出错？'));
                    const feedback = make('a', 'bilifix-opus-feedback');
                    feedback.textContent = '点击复制链接并反馈';
                    feedback.href = issueUrl;
                    feedback.addEventListener('click', event => {
                      const bridge = window.BiliFixBridge;
                      if (!bridge || typeof bridge.reportArticleIssue !== 'function') return;
                      event.preventDefault();
                      try {
                        bridge.reportArticleIssue(articleUrl);
                      } catch (error) {
                        console.error('[BiliFix] article feedback failed', error);
                      }
                    });
                    footer.appendChild(feedback);
                    reader.appendChild(footer);
                    while (root.firstChild) root.removeChild(root.firstChild);
                    root.appendChild(reader);
                    root.dataset.bilifixRendered = articleUrl;
                    return JSON.stringify({
                      status: 'rendered',
                      cvid: info.id || 0,
                      dynamicId: state.dynamicId || String(opus.opus_id || ''),
                      paragraphs: paragraphs.length,
                      images: gallery.length,
                      imagePreview: imagePreviewEnabled
                    });
                  } catch (error) {
                    return `bilifix:error:${error && error.message || error}`;
                  }
                })()
                """
                .replace("__BILIFIX_IMAGE_PREVIEW_ENABLED__",
                        imagePreviewEnabled ? "true" : "false")
                .replace("__BILIFIX_ARTICLE_URL__", JSONObject.quote(articleUrl))
                .replace("__BILIFIX_ISSUE_URL__", JSONObject.quote(PROJECT_NEW_ISSUE_URL));
    }
}
