/**
 * 文件作用：以 Mockito 单元测试覆盖 TagService 的创建与列表逻辑，重点校验名称去空格、重复名冲突、参数边界校验与按用户隔离查询。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. @ExtendWith(MockitoExtension.class) 配合 @Mock TagMapper、@InjectMocks TagService 完全隔离数据库；@BeforeAll 通过 TableInfoHelper 初始化 Tag 实体 TableInfo 以支持 Lambda 列名解析。
 * 2. createTag 验证入参 "  java  " 先 trim 再落库，插入前用 selectCount 判重，回填自增 tagId 后返回 TagResponse，并抓取实体断言 userId=9、name 已去空格。
 * 3. rejectsDuplicateName 让 selectCount 返回 1，断言抛 BusinessException(NAME_CONFLICT) 且永不调用 insert；mapsDuplicateKeyExceptionToNameConflict 覆盖并发下数据库唯一键冲突（DuplicateKeyException）降级为同一业务错误码。
 * 4. rejectsBlankName 与 rejectsNameLongerThanFiftyChars 覆盖空白名与超过 50 字符的边界校验，均抛 PARAM_INVALID，并用 verifyNoInteractions 证明未触达 Mapper。
 * 5. listsOnlyOwnTagsOrderedByName 抓取 LambdaQueryWrapper，断言查询条件含 user_id、排序为 ORDER BY name ASC，并返回按查询顺序映射的 TagResponse 列表。
 */
package com.campus.notes.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.tag.dto.CreateTagRequest;
import com.campus.notes.tag.dto.TagResponse;

@ExtendWith(MockitoExtension.class)
class TagServiceTest {

    @Mock
    TagMapper tagMapper;

    @InjectMocks
    TagService tagService;

    @BeforeAll
    static void initTableInfo() {
        // Resolving Tag::getUserId / Tag::getName to column names requires the entity's
        // TableInfo; a plain Mockito test has no MyBatis-Plus bootstrap to register it.
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), Tag.class);
    }

    @Test
    void createTag() {
        when(tagMapper.selectCount(any())).thenReturn(0L);
        when(tagMapper.insert(any(Tag.class))).thenAnswer(invocation -> {
            Tag tag = invocation.getArgument(0);
            tag.setTagId(1L);
            return 1;
        });

        TagResponse response = tagService.create(9L, new CreateTagRequest("  java  "));

        assertThat(response.tagId()).isEqualTo(1L);
        assertThat(response.name()).isEqualTo("java");

        ArgumentCaptor<Tag> captor = ArgumentCaptor.forClass(Tag.class);
        verify(tagMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(9L);
        assertThat(captor.getValue().getName()).isEqualTo("java");
    }

    @Test
    void rejectsDuplicateName() {
        when(tagMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> tagService.create(9L, new CreateTagRequest("java")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NAME_CONFLICT));

        verify(tagMapper, never()).insert(any(Tag.class));
    }

    @Test
    void mapsDuplicateKeyExceptionToNameConflict() {
        when(tagMapper.selectCount(any())).thenReturn(0L);
        when(tagMapper.insert(any(Tag.class))).thenThrow(new DuplicateKeyException("duplicate"));

        assertThatThrownBy(() -> tagService.create(9L, new CreateTagRequest("java")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NAME_CONFLICT));
    }

    @Test
    void rejectsCreateWhenTagLimitReached() {
        when(tagMapper.selectCount(any())).thenReturn(200L);

        assertThatThrownBy(() -> tagService.create(9L, new CreateTagRequest("java")))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(e.getMessage()).contains("标签数量已达上限");
                });
        verify(tagMapper, never()).insert(any(Tag.class));
    }

    @Test
    void rejectsBlankName() {
        assertThatThrownBy(() -> tagService.create(9L, new CreateTagRequest("   ")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(tagMapper);
    }

    @Test
    void rejectsNameLongerThanFiftyChars() {
        assertThatThrownBy(() -> tagService.create(9L, new CreateTagRequest("a".repeat(51))))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(tagMapper);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void listsOnlyOwnTagsOrderedByName() {
        when(tagMapper.selectList(any())).thenReturn(List.of(
                tag(2L, "rust"),
                tag(1L, "java")));

        List<TagResponse> responses = tagService.list(9L);

        assertThat(responses).containsExactly(
                new TagResponse(2L, "rust"),
                new TagResponse(1L, "java"));

        ArgumentCaptor<LambdaQueryWrapper<Tag>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(tagMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment())
                .contains("user_id")
                .contains("ORDER BY name ASC");
        assertThat(captor.getValue().getParamNameValuePairs()).containsValue(9L);
    }

    private static Tag tag(Long tagId, String name) {
        Tag tag = new Tag();
        tag.setTagId(tagId);
        tag.setUserId(9L);
        tag.setName(name);
        return tag;
    }
}
