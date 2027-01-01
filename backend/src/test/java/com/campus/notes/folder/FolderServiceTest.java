/**
 * 文件作用：验证目录服务 FolderService 的创建与列表逻辑，重点覆盖名称规范化、层级深度、循环父链与用户隔离等约束。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 使用 @ExtendWith(MockitoExtension.class) + @Mock FolderMapper + @InjectMocks，让 selectCount/selectOne/insert/selectList 全部由 Mockito 按用例打桩。
 * 2. create 用例用 ArgumentCaptor 捕获插入的 Folder，确认 userId 取自入参、parentId 为空表示根目录，并断言名称两侧空格被 trim。
 * 3. 通过链式 thenReturn 构造父目录链，验证允许的最大深度（第 5 层）通过，而第 6 层抛 PARAM_INVALID。
 * 4. 构造 1↔2 互相引用的父链，验证遍历层数上限可阻止死循环并抛 PARAM_INVALID；父目录不存在时抛 RESOURCE_NOT_FOUND。
 * 5. 校验空白名与超过 50 字符的名称在访问 Mapper 前即被拒绝（verifyNoInteractions），重名预检查抛 NAME_CONFLICT，且并发下 DuplicateKeyException 被转换为同一错误码；list 仅返回当前用户目录并保持 Mapper 返回顺序。
 */
package com.campus.notes.folder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.folder.dto.CreateFolderRequest;
import com.campus.notes.folder.dto.FolderResponse;

@ExtendWith(MockitoExtension.class)
class FolderServiceTest {

    @Mock
    FolderMapper folderMapper;

    @InjectMocks
    FolderService folderService;

    @Test
    void createRootFolder() {
        when(folderMapper.selectCount(any())).thenReturn(0L);
        when(folderMapper.insert(any(Folder.class))).thenAnswer(invocation -> {
            Folder folder = invocation.getArgument(0);
            folder.setFolderId(1L);
            return 1;
        });

        FolderResponse response = folderService.create(9L, new CreateFolderRequest("  root  ", null));

        assertThat(response.folderId()).isEqualTo(1L);
        assertThat(response.parentId()).isNull();
        assertThat(response.name()).isEqualTo("root");

        ArgumentCaptor<Folder> captor = ArgumentCaptor.forClass(Folder.class);
        verify(folderMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(9L);
        assertThat(captor.getValue().getParentId()).isNull();
        assertThat(captor.getValue().getName()).isEqualTo("root");
        verify(folderMapper, never()).selectOne(any());
    }

    @Test
    void createChildFolder() {
        when(folderMapper.selectOne(any())).thenReturn(folder(1L, null, "root"));
        when(folderMapper.selectCount(any())).thenReturn(0L);
        when(folderMapper.insert(any(Folder.class))).thenAnswer(invocation -> {
            Folder folder = invocation.getArgument(0);
            folder.setFolderId(2L);
            return 1;
        });

        FolderResponse response = folderService.create(9L, new CreateFolderRequest("child", 1L));

        assertThat(response.folderId()).isEqualTo(2L);
        assertThat(response.parentId()).isEqualTo(1L);
        assertThat(response.name()).isEqualTo("child");
    }

    @Test
    void createFolderAtMaxDepthAllowed() {
        // Parent chain 4 -> 3 -> 2 -> 1(root): the new folder is depth 5.
        when(folderMapper.selectOne(any()))
                .thenReturn(folder(4L, 3L, "d4"))
                .thenReturn(folder(3L, 2L, "d3"))
                .thenReturn(folder(2L, 1L, "d2"))
                .thenReturn(folder(1L, null, "root"));
        when(folderMapper.selectCount(any())).thenReturn(0L);
        when(folderMapper.insert(any(Folder.class))).thenAnswer(invocation -> {
            Folder folder = invocation.getArgument(0);
            folder.setFolderId(5L);
            return 1;
        });

        FolderResponse response = folderService.create(9L, new CreateFolderRequest("d5", 4L));

        assertThat(response.folderId()).isEqualTo(5L);
        assertThat(response.parentId()).isEqualTo(4L);
        assertThat(response.name()).isEqualTo("d5");
    }

    @Test
    void rejectsDepthSix() {
        // Parent chain 5 -> 4 -> 3 -> 2 -> 1(root): parent depth is 5, child would be depth 6.
        when(folderMapper.selectOne(any()))
                .thenReturn(folder(5L, 4L, "d5"))
                .thenReturn(folder(4L, 3L, "d4"))
                .thenReturn(folder(3L, 2L, "d3"))
                .thenReturn(folder(2L, 1L, "d2"))
                .thenReturn(folder(1L, null, "root"));

        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("d6", 5L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verify(folderMapper, never()).insert(any(Folder.class));
    }

    @Test
    void rejectsCreateWhenFolderLimitReached() {
        when(folderMapper.selectCount(any())).thenReturn(200L);

        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("新目录", null)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(e.getMessage()).contains("文件夹数量已达上限");
                });
        verify(folderMapper, never()).insert(any(Folder.class));
    }

    @Test
    void rejectsCyclicParentChain() {
        when(folderMapper.selectOne(any()))
                .thenReturn(folder(2L, 1L, "b"))
                .thenReturn(folder(1L, 2L, "a"))
                .thenReturn(folder(2L, 1L, "b"))
                .thenReturn(folder(1L, 2L, "a"))
                .thenReturn(folder(2L, 1L, "b"))
                .thenReturn(folder(1L, 2L, "a"));

        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("loop", 2L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verify(folderMapper, never()).insert(any(Folder.class));
    }

    @Test
    void rejectsDuplicateName() {
        when(folderMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("root", null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NAME_CONFLICT));

        verify(folderMapper, never()).insert(any(Folder.class));
    }

    @Test
    void mapsDuplicateKeyExceptionToNameConflict() {
        when(folderMapper.selectCount(any())).thenReturn(0L);
        when(folderMapper.insert(any(Folder.class))).thenThrow(new DuplicateKeyException("duplicate"));

        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("root", null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NAME_CONFLICT));
    }

    @Test
    void rejectsForeignParent() {
        when(folderMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("child", 99L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        verify(folderMapper, never()).insert(any(Folder.class));
    }

    @Test
    void rejectsBlankName() {
        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("   ", null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(folderMapper);
    }

    @Test
    void rejectsNameLongerThanFiftyChars() {
        assertThatThrownBy(() -> folderService.create(9L, new CreateFolderRequest("a".repeat(51), null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(folderMapper);
    }

    @Test
    void listsOnlyOwnFolders() {
        when(folderMapper.selectList(any())).thenReturn(List.of(
                folder(2L, null, "beta"),
                folder(1L, null, "alpha")));

        List<FolderResponse> responses = folderService.list(9L);

        assertThat(responses).containsExactly(
                new FolderResponse(2L, null, "beta"),
                new FolderResponse(1L, null, "alpha"));
    }

    private static Folder folder(Long folderId, Long parentId, String name) {
        Folder folder = new Folder();
        folder.setFolderId(folderId);
        folder.setUserId(9L);
        folder.setParentId(parentId);
        folder.setName(name);
        return folder;
    }
}
