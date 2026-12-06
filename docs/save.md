**CHƯƠNG 1: TÀI LIỆU YÊU CẦU NGƯỜI DÙNG (URD)**

**1.1 Bối cảnh và khảo sát hiện trạng**

**1.1.1 Nợ tài liệu trong kỹ thuật phần mềm**

Trong quá trình phát triển phần mềm, mã nguồn thay đổi liên tục nhưng tài liệu đi kèm (README, Wiki, hướng dẫn module, tài liệu API...) thường không được cập nhật tương ứng. Khoảng cách này được gọi là nợ tài liệu (documentation debt): tài liệu dần lỗi thời, gây hiểu sai cho lập trình viên mới, kéo dài thời gian hội nhập và làm giảm độ tin cậy của cả những công cụ AI dựa vào tài liệu dự án.

**1.1.2 Số liệu từ nghiên cứu thực nghiệm**

Nghiên cứu của Tan và cộng sự phân tích hơn 3.000 kho lưu trữ GitHub và cho thấy vấn đề này rất phổ biến:

| **Chỉ số** | **Giá trị** |
| --- | --- |
| Số kho GitHub được phân tích | Hơn 3.000 |
| Dự án phổ biến nhất chứa tham chiếu mã lỗi thời trong tài liệu | 28,9% |
| Dự án có tài liệu bị thay đổi trong suốt lịch sử phát triển | 82,3% |
| Thời gian tài liệu lỗi thời tồn tại mà không bị phát hiện | 4,2 - 4,7 năm |

Sự không nhất quán giữa tài liệu và mã nguồn tồn tại rất lâu mà không có cơ chế phát hiện tự động. Đây là động lực trực tiếp của dự án LivingDocs.

**1.1.3 Công cụ DOCER và các khoảng trống nghiên cứu**

Để giải quyết vấn đề, nhóm tác giả đề xuất DOCER - công cụ tự động phát hiện các tham chiếu phần tử mã lỗi thời bằng cách đối chiếu tài liệu với lịch sử phát triển mã nguồn. DOCER xác định được các tham chiếu tới lớp, phương thức, biến đã bị xóa hoặc đổi tên trong README và GitHub Wiki. Tuy nhiên vẫn còn bốn khoảng trống:

| **STT** | **Khoảng trống** | **Mô tả** | **Hướng giải quyết của LivingDocs** |
| --- | --- | --- | --- |
| 1 | Phạm vi bao phủ tài liệu hạn chế | Chủ yếu xử lý tài liệu dạng văn bản (README, Wiki); chưa hỗ trợ sơ đồ kiến trúc, hình ảnh, PDF, video | Hỗ trợ nhiều loại tài liệu hơn README (API Reference, Module Guide, ADR...) thông qua hệ thống mẫu tài liệu |
| 2 | Hiểu biết ngữ nghĩa hạn chế | Chỉ phát hiện khi phần tử mã bị xóa hoặc đổi tên; bỏ sót thay đổi hành vi, tái cấu trúc kiến trúc | Dùng LLM phân tích sai lệch ngữ nghĩa trên diff mã đã được xác minh |
| 3 | Độ chính xác phân tích mã - tài liệu | Dựa vào biểu thức chính quy nên dễ dương tính giả (comment, changelog, cấu trúc đặc thù ngôn ngữ) | Phân tích mã bằng cây cú pháp trừu tượng (AST) |
| 4 | Thiếu tích hợp CI/CD | Developer phải chạy phân tích thủ công | Tích hợp GitHub Actions: tự động kiểm tra mỗi khi tạo hoặc cập nhật Pull Request |

**1.1.4 Giải pháp đề xuất: LivingDocs**

LivingDocs là hệ thống bảo trì tài liệu hỗ trợ bởi AI, liên tục phát hiện và xử lý sự sai lệch tài liệu (documentation drift) trong vòng đời phát triển phần mềm:

- Phát hiện sai lệch: kết hợp phân tích AST, truy xuất tài liệu liên quan (RAG) và LLM để xác định tài liệu đã lỗi thời hay chưa khi Pull Request thay đổi mã.

- Đề xuất cập nhật: không chỉ báo lỗi mà còn sinh đề xuất sửa tài liệu dựa trên thay đổi mã đã xác minh, hiển thị ngay trong quy trình review.

- Tự động sinh và cập nhật tài liệu: đọc mã nguồn để tạo tài liệu theo mẫu được quản lý; tự tạo phiên bản mới khi mã thay đổi.

- Quy trình kiểm soát 2 cấp: Staff Reviewer xác minh nội dung so với mã nguồn và mẫu; Manager Approver phê duyệt cuối cùng trước khi xuất bản hoặc commit.

- Truy vết đầy đủ: mọi thay đổi ghi vào changelog có kiểm soát phiên bản, gán cho vai trò thực hiện (AI, Staff hoặc Manager), có thể kiểm toán và hoàn tác.

Nguyên tắc cốt lõi: tự động hóa nằm hoàn toàn trong tầm kiểm soát của con người - AI đề xuất, con người duyệt.

**1.1.5 Tài liệu tham khảo**

- Tan, W. S., Wagner, M., Treude, C. - nghiên cứu về phát hiện tài liệu phần mềm lỗi thời và công cụ DOCER (bổ sung đầy đủ tên bài báo, năm, DOI/URL khi hoàn thiện trích dẫn).

**1.2 Nhận diện 5 nhóm tác nhân (Actor)**

Hệ thống có 5 nhóm tác nhân tương ứng 5 vai trò phân quyền (RBAC):

| **STT** | **Actor** | **Mã vai trò** | **Mô tả** | **Trách nhiệm chính** |
| --- | --- | --- | --- | --- |
| 1 | Developer (Tác giả) | DEVELOPER | Lập trình viên tạo, sửa mã nguồn và là tác giả tài liệu | Kết nối GitHub; yêu cầu AI sinh tài liệu; xử lý cảnh báo sai lệch; xem và chấp nhận bản tự cập nhật; gửi tài liệu vào quy trình duyệt |
| 2 | Staff Reviewer (Người xem xét) | STAFF | Người xem xét cấp 1 đối với tài liệu do AI tạo hoặc tự cập nhật | Kiểm tra cấu trúc theo mẫu và tính nhất quán với mã; bình luận, sửa lỗi nhỏ; duyệt chuyển Manager hoặc từ chối |
| 3 | Manager Approver (Người phê duyệt) | MANAGER | Người phê duyệt cuối cùng, quyết định tài liệu được xuất bản hoặc commit | Phê duyệt hoặc từ chối; xem audit trail; khôi phục bản đã duyệt; cấu hình chính sách duyệt và chính sách merge |
| 4 | Tech Lead (Chủ sở hữu tài liệu) | TECH_LEAD | Người chịu trách nhiệm chất lượng tài liệu của kho mã | Giám sát dashboard độ mới và độ bao phủ; quản lý mẫu, bộ sưu tập, chính sách tự cập nhật; xuất báo cáo tuân thủ |
| 5 | System Admin (Quản trị viên) | ADMIN | Người quản trị toàn hệ thống | Quản lý người dùng và phân quyền; cấu hình GitHub App, webhook, CI token, AI; giám sát job nền và audit log |

Luồng làm việc giữa các Actor: Developer gửi tài liệu, Staff Reviewer xem xét cấp 1, Manager Approver phê duyệt cuối, sau đó xuất bản hoặc commit lên GitHub. Tech Lead giám sát chất lượng chung; System Admin vận hành nền tảng.